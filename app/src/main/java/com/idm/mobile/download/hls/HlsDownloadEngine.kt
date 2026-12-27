package com.idm.mobile.download.hls

import android.content.Context
import android.util.Log
import com.idm.mobile.download.MultiThreadDownloadEngine
import com.idm.mobile.ui.i18n.LanguageManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class HlsProgress(
    val downloadedSegments: Int,
    val totalSegments: Int,
    val downloadedBytes: Long,
    val speedBytesPerSec: Long,
    val phase: String,
    val activeThreads: Int = 8,
    val remuxPercent: Int = -1
)

private class RateLimitException(
    val statusCode: Int,
    val retryAfterSeconds: Long?,
    url: String
) : IOException("HTTP $statusCode ($url)")

/**
 * TCP AIMD-style dynamic concurrency gate:
 * - Starts at full speed (8 concurrent workers).
 * - On HTTP 429/503, steps down smoothly (8 -> 5 -> 3 -> 2).
 * - After 20 consecutive clean segments, steps back up (+1) toward maxConcurrency.
 */
private class AdaptiveConcurrencyController(
    private val minLimit: Int = 2,
    private val maxLimit: Int = 8,
    private val rampUpThreshold: Int = 20
) {
    private val mutex = Mutex()
    private val waiters = ArrayDeque<CompletableDeferred<Unit>>()
    private var activeCount = 0
    private var limit = maxLimit
    private var consecutiveSuccesses = 0

    @Volatile
    var currentLimit: Int = maxLimit
        private set

    suspend fun acquire() {
        var deferred: CompletableDeferred<Unit>? = null
        mutex.withLock {
            if (activeCount < limit) {
                activeCount++
                return
            }
            deferred = CompletableDeferred()
            waiters.addLast(deferred!!)
        }
        try {
            deferred!!.await()
        } catch (ce: CancellationException) {
            var removedBeforeWake = false
            mutex.withLock {
                removedBeforeWake = waiters.remove(deferred)
            }
            if (!removedBeforeWake && deferred!!.isCompleted && !deferred!!.isCancelled) {
                // Slot was already granted to us right as we were cancelled; release it back!
                release()
            }
            throw ce
        }
    }

    suspend fun release() {
        mutex.withLock {
            activeCount = (activeCount - 1).coerceAtLeast(0)
            wakeWaitersLocked()
        }
    }

    suspend fun onSegmentSuccess() {
        mutex.withLock {
            if (limit < maxLimit) {
                consecutiveSuccesses++
                if (consecutiveSuccesses >= rampUpThreshold) {
                    consecutiveSuccesses = 0
                    limit = (limit + 1).coerceAtMost(maxLimit)
                    currentLimit = limit
                    Log.i("HlsAIMD", "Ramping up HLS concurrency -> $limit threads")
                    wakeWaitersLocked()
                }
            }
        }
    }

    suspend fun onRateLimited() {
        mutex.withLock {
            consecutiveSuccesses = 0
            val nextLimit = when {
                limit >= 7 -> 5
                limit >= 5 -> 3
                else -> minLimit
            }.coerceAtLeast(minLimit)
            if (nextLimit != limit) {
                limit = nextLimit
                currentLimit = limit
                Log.w("HlsAIMD", "Rate-limit detected! Stepping down HLS concurrency -> $limit threads")
            }
        }
    }

    private fun wakeWaitersLocked() {
        while (activeCount < limit && waiters.isNotEmpty()) {
            val next = waiters.removeFirst()
            if (next.complete(Unit)) {
                activeCount++
            }
        }
    }
}

class HlsDownloadEngine(
    private val client: OkHttpClient = MultiThreadDownloadEngine.defaultClient(),
    private val maxConcurrency: Int = 8,
    private val maxRetries: Int = 4,
    private val maxRateLimitRetries: Int = 10
) {
    private val parser = HlsPlaylistParser(client)

    suspend fun downloadAndRemuxToDownloads(
        context: Context,
        playlistUrl: String,
        audioPlaylistUrl: String?,
        cookie: String,
        userAgent: String,
        referer: String,
        workDir: File,
        outputBaseName: String,
        onProgress: suspend (HlsProgress) -> Unit
    ): HlsExportResult = withContext(Dispatchers.IO) {
        workDir.mkdirs()

        val controller = AdaptiveConcurrencyController(minLimit = 2, maxLimit = maxConcurrency)
        val rateLimitUntilMs = AtomicLong(0L)
        val rateLimitHits = AtomicInteger(0)

        // 1. Fetch and resolve MediaPlaylist
        val parsedVideo = parser.fetchAndParse(playlistUrl, cookie, userAgent, referer)
        val videoPlaylist = when (parsedVideo) {
            is HlsPlaylist.MediaPlaylist -> parsedVideo
            is HlsPlaylist.MasterPlaylist -> {
                val best = parsedVideo.variants.first()
                when (val sub = parser.fetchAndParse(best.url, cookie, userAgent, referer)) {
                    is HlsPlaylist.MediaPlaylist -> sub
                    is HlsPlaylist.MasterPlaylist -> throw IOException("İç içe master playlist desteklenmiyor")
                }
            }
        }

        val audioPlaylist: HlsPlaylist.MediaPlaylist? = if (!audioPlaylistUrl.isNullOrBlank()) {
            runCatching {
                when (val parsedAudio = parser.fetchAndParse(audioPlaylistUrl, cookie, userAgent, referer)) {
                    is HlsPlaylist.MediaPlaylist -> parsedAudio
                    is HlsPlaylist.MasterPlaylist -> null
                }
            }.getOrNull()
        } else {
            null
        }

        val totalSegments = videoPlaylist.segments.size + (audioPlaylist?.segments?.size ?: 0)
        val completedSegments = AtomicInteger(0)
        val totalBytes = AtomicLong(0L)
        val keyCache = ConcurrentHashMap<String, ByteArray>()

        // 2. Download optional EXT-X-MAP init segments
        val videoInitFile = videoPlaylist.mapUri?.let { mapUrl ->
            val target = File(workDir, "video_init.bin")
            if (!target.exists() || target.length() == 0L) {
                val bytes = downloadBytesWithRetry(
                    mapUrl, cookie, userAgent, referer, rateLimitUntilMs, rateLimitHits, controller
                )
                writeAtomically(target, bytes)
            }
            target
        }

        val audioInitFile = audioPlaylist?.mapUri?.let { mapUrl ->
            val target = File(workDir, "audio_init.bin")
            if (!target.exists() || target.length() == 0L) {
                val bytes = downloadBytesWithRetry(
                    mapUrl, cookie, userAgent, referer, rateLimitUntilMs, rateLimitHits, controller
                )
                writeAtomically(target, bytes)
            }
            target
        }

        // Pre-count already downloaded segments for seamless Resume
        val videoSegmentFiles = videoPlaylist.segments.map { seg ->
            File(workDir, String.format(Locale.US, "v_seg_%06d.bin", seg.index))
        }
        val audioSegmentFiles = audioPlaylist?.segments?.map { seg ->
            File(workDir, String.format(Locale.US, "a_seg_%06d.bin", seg.index))
        }.orEmpty()

        for (f in videoSegmentFiles) {
            if (f.exists() && f.length() > 0L) {
                completedSegments.incrementAndGet()
                totalBytes.addAndGet(f.length())
            }
        }
        for (f in audioSegmentFiles) {
            if (f.exists() && f.length() > 0L) {
                completedSegments.incrementAndGet()
                totalBytes.addAndGet(f.length())
            }
        }

        onProgress(
            HlsProgress(
                downloadedSegments = completedSegments.get(),
                totalSegments = totalSegments,
                downloadedBytes = totalBytes.get(),
                speedBytesPerSec = 0L,
                phase = "İndiriliyor",
                activeThreads = controller.currentLimit
            )
        )

        // 3. Download remaining video + audio segments with dynamic AIMD concurrency (starts at 8!)
        coroutineScope {
            val monitorJob = launch {
                var lastBytes = totalBytes.get()
                var lastTime = System.currentTimeMillis()
                while (isActive) {
                    delay(450L)
                    val now = System.currentTimeMillis()
                    val currentBytes = totalBytes.get()
                    val deltaMs = (now - lastTime).coerceAtLeast(1L)
                    val speed = ((currentBytes - lastBytes) * 1000L) / deltaMs
                    lastBytes = currentBytes
                    lastTime = now
                    val s = LanguageManager.strings(context)
                    val coolingDown = rateLimitUntilMs.get() > now
                    val phaseText = if (coolingDown) {
                        s.phaseRateLimit429
                    } else {
                        s.phaseDownloading
                    }
                    onProgress(
                        HlsProgress(
                            downloadedSegments = completedSegments.get(),
                            totalSegments = totalSegments,
                            downloadedBytes = currentBytes,
                            speedBytesPerSec = if (coolingDown) 0L else speed.coerceAtLeast(0L),
                            phase = phaseText,
                            activeThreads = controller.currentLimit
                        )
                    )
                }
            }

            try {
                val tasks = buildList {
                    videoPlaylist.segments.forEachIndexed { idx, segment ->
                        val destFile = videoSegmentFiles[idx]
                        if (!destFile.exists() || destFile.length() == 0L) {
                            add(
                                async(Dispatchers.IO) {
                                    controller.acquire()
                                    try {
                                        downloadSingleSegment(
                                            segment = segment,
                                            destFile = destFile,
                                            cookie = cookie,
                                            userAgent = userAgent,
                                            referer = referer,
                                            keyCache = keyCache,
                                            rateLimitUntilMs = rateLimitUntilMs,
                                            rateLimitHits = rateLimitHits,
                                            controller = controller
                                        )
                                        controller.onSegmentSuccess()
                                        completedSegments.incrementAndGet()
                                        totalBytes.addAndGet(destFile.length())
                                    } finally {
                                        controller.release()
                                    }
                                }
                            )
                        }
                    }

                    audioPlaylist?.segments?.forEachIndexed { idx, segment ->
                        val destFile = audioSegmentFiles[idx]
                        if (!destFile.exists() || destFile.length() == 0L) {
                            add(
                                async(Dispatchers.IO) {
                                    controller.acquire()
                                    try {
                                        downloadSingleSegment(
                                            segment = segment,
                                            destFile = destFile,
                                            cookie = cookie,
                                            userAgent = userAgent,
                                            referer = referer,
                                            keyCache = keyCache,
                                            rateLimitUntilMs = rateLimitUntilMs,
                                            rateLimitHits = rateLimitHits,
                                            controller = controller
                                        )
                                        controller.onSegmentSuccess()
                                        completedSegments.incrementAndGet()
                                        totalBytes.addAndGet(destFile.length())
                                    } finally {
                                        controller.release()
                                    }
                                }
                            )
                        }
                    }
                }
                tasks.awaitAll()
            } catch (ce: CancellationException) {
                onProgress(
                    HlsProgress(
                        downloadedSegments = completedSegments.get(),
                        totalSegments = totalSegments,
                        downloadedBytes = totalBytes.get(),
                        speedBytesPerSec = 0L,
                        phase = "Duraklatıldı",
                        activeThreads = controller.currentLimit
                    )
                )
                throw ce
            } finally {
                monitorJob.cancel()
            }
        }

        // 4. Remux cleanly into public Downloads .mp4 (FFmpeg -c copy + aac_adtstoasc -> MediaMuxer -> .ts fallback)
        val remuxStrings = LanguageManager.strings(context)
        onProgress(
            HlsProgress(
                downloadedSegments = totalSegments,
                totalSegments = totalSegments,
                downloadedBytes = totalBytes.get(),
                speedBytesPerSec = 0L,
                phase = remuxStrings.phaseMergingMp4,
                activeThreads = controller.currentLimit,
                remuxPercent = 0
            )
        )

        HlsRemuxer.remuxDirectlyToDownloads(
            context = context,
            workDir = workDir,
            outputBaseName = outputBaseName,
            videoSegmentFiles = videoSegmentFiles,
            initMapFile = videoInitFile,
            isFmp4 = videoPlaylist.isFmp4,
            totalDurationSec = videoPlaylist.totalDurationSec,
            audioSegmentFiles = audioSegmentFiles,
            audioInitMapFile = audioInitFile,
            onRemuxProgress = { remuxPct ->
                runBlocking {
                    onProgress(
                        HlsProgress(
                            downloadedSegments = totalSegments,
                            totalSegments = totalSegments,
                            downloadedBytes = totalBytes.get(),
                            speedBytesPerSec = 0L,
                            phase = remuxStrings.phaseMergingMp4Pct(remuxPct),
                            activeThreads = controller.currentLimit,
                            remuxPercent = remuxPct
                        )
                    )
                }
            }
        )
    }

    private suspend fun downloadSingleSegment(
        segment: HlsSegment,
        destFile: File,
        cookie: String,
        userAgent: String,
        referer: String,
        keyCache: ConcurrentHashMap<String, ByteArray>,
        rateLimitUntilMs: AtomicLong,
        rateLimitHits: AtomicInteger,
        controller: AdaptiveConcurrencyController
    ) {
        val rawData = downloadBytesWithRetry(
            segment.url, cookie, userAgent, referer, rateLimitUntilMs, rateLimitHits, controller
        )
        val finalData = if (segment.key != null && segment.key.method == "AES-128" && !segment.key.uri.isNullOrBlank()) {
            val keyUri = segment.key.uri
            val keyBytes = keyCache[keyUri] ?: downloadBytesWithRetry(
                keyUri, cookie, userAgent, referer, rateLimitUntilMs, rateLimitHits, controller
            ).also {
                if (it.size != 16) {
                    throw IOException("Geçersiz AES-128 anahtar uzunluğu: ${it.size} bayt")
                }
                keyCache[keyUri] = it
            }
            val ivBytes = buildAesIv(segment.key.ivHex, segment.sequenceNumber)
            decryptAes128(rawData, keyBytes, ivBytes)
        } else {
            rawData
        }
        writeAtomically(destFile, finalData)
    }

    private suspend fun downloadBytesWithRetry(
        url: String,
        cookie: String,
        userAgent: String,
        referer: String,
        rateLimitUntilMs: AtomicLong,
        rateLimitHits: AtomicInteger,
        controller: AdaptiveConcurrencyController
    ): ByteArray {
        var lastException: Exception? = null
        var normalAttempts = 0
        var rateLimitAttempts = 0

        while (true) {
            val cooldownRemaining = rateLimitUntilMs.get() - System.currentTimeMillis()
            if (cooldownRemaining > 0L) {
                val jitter = ThreadLocalRandom.current().nextLong(100L, 450L)
                delay(cooldownRemaining + jitter)
            }

            try {
                return downloadBytesOnce(url, cookie, userAgent, referer)
            } catch (ce: CancellationException) {
                throw ce
            } catch (rle: RateLimitException) {
                lastException = rle
                rateLimitAttempts++
                val totalHits = rateLimitHits.incrementAndGet()
                controller.onRateLimited()
                if (rateLimitAttempts > maxRateLimitRetries) {
                    throw rle
                }

                val backoffMs = if (rle.retryAfterSeconds != null && rle.retryAfterSeconds in 1L..60L) {
                    rle.retryAfterSeconds * 1000L
                } else {
                    when (rateLimitAttempts) {
                        1 -> 2_000L
                        2 -> 4_000L
                        3 -> 7_000L
                        4 -> 12_000L
                        5 -> 18_000L
                        else -> 25_000L
                    }
                }
                val newUntil = System.currentTimeMillis() + backoffMs
                rateLimitUntilMs.accumulateAndGet(newUntil) { prev, next -> maxOf(prev, next) }
                Log.w(TAG, "HTTP ${rle.statusCode} rate-limit (#$totalHits, attempt $rateLimitAttempts/$maxRateLimitRetries), cooling ${backoffMs}ms")
                val jitter = ThreadLocalRandom.current().nextLong(150L, 600L)
                delay(backoffMs + jitter)
            } catch (e: Exception) {
                lastException = e
                normalAttempts++
                if (normalAttempts >= maxRetries) {
                    throw lastException
                }
                delay(600L * normalAttempts)
            }
        }
    }

    private suspend fun downloadBytesOnce(
        url: String,
        cookie: String,
        userAgent: String,
        referer: String
    ): ByteArray {
        val request = Request.Builder()
            .url(url)
            .apply {
                if (userAgent.isNotBlank()) header("User-Agent", userAgent)
                if (referer.isNotBlank()) header("Referer", referer)
                if (cookie.isNotBlank()) header("Cookie", cookie)
            }
            .build()

        val call = client.newCall(request)
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion {
            call.cancel()
        }
        return try {
            call.execute().use { response ->
                if (response.code == 429 || response.code == 503) {
                    val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
                    throw RateLimitException(response.code, retryAfter, url)
                }
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code} ($url)")
                }
                response.body?.bytes() ?: throw IOException("Boş segment yanıtı")
            }
        } catch (io: IOException) {
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("Segment indirme iptal edildi", io)
            }
            throw io
        } finally {
            handle?.dispose()
        }
    }

    private fun writeAtomically(destFile: File, data: ByteArray) {
        val tmpFile = File(destFile.parentFile, "${destFile.name}.tmp")
        FileOutputStream(tmpFile).use { out ->
            out.write(data)
            out.flush()
        }
        if (destFile.exists()) destFile.delete()
        if (!tmpFile.renameTo(destFile)) {
            tmpFile.copyTo(destFile, overwrite = true)
            tmpFile.delete()
        }
    }

    private fun decryptAes128(encrypted: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(encrypted)
    }

    private fun buildAesIv(ivHex: String?, sequenceNumber: Long): ByteArray {
        if (!ivHex.isNullOrBlank()) {
            val cleaned = ivHex.removePrefix("0x").removePrefix("0X").padStart(32, '0')
            if (cleaned.length == 32) {
                val out = ByteArray(16)
                for (i in 0 until 16) {
                    out[i] = cleaned.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                }
                return out
            }
        }
        return ByteBuffer.allocate(16)
            .putLong(0L)
            .putLong(sequenceNumber)
            .array()
    }

    companion object {
        private const val TAG = "HlsDownloadEngine"
    }
}

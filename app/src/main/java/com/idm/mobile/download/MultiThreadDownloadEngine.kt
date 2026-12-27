package com.idm.mobile.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class ServerProbeResult(
    val totalBytes: Long,
    val supportsRange: Boolean,
    val contentType: String
)

data class ChunkState(
    val startByte: Long,
    val endByte: Long,
    val downloaded: AtomicLong
) {
    val totalLength: Long get() = endByte - startByte + 1L
    val currentOffset: Long get() = startByte + downloaded.get()
    val isFinished: Boolean get() = currentOffset > endByte
}

class MultiThreadDownloadEngine(
    private val client: OkHttpClient = defaultClient()
) {

    suspend fun probeServer(
        url: String,
        cookie: String,
        userAgent: String,
        referer: String
    ): ServerProbeResult = withContext(Dispatchers.IO) {
        val request = buildRequest(url, cookie, userAgent, referer)
            .header("Range", "bytes=0-0")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw IOException("Sunucu hatası: HTTP ${response.code}")
            }

            val contentType = response.header("Content-Type").orEmpty()
            if (response.code == 206) {
                val contentRange = response.header("Content-Range").orEmpty()
                val total = parseTotalFromContentRange(contentRange)
                return@withContext ServerProbeResult(
                    totalBytes = total,
                    supportsRange = total > 0L,
                    contentType = contentType
                )
            }

            val contentLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
            val acceptRanges = response.header("Accept-Ranges").orEmpty()
            ServerProbeResult(
                totalBytes = contentLength,
                supportsRange = acceptRanges.equals("bytes", ignoreCase = true) && contentLength > 0L,
                contentType = contentType
            )
        }
    }

    fun chooseThreadCount(totalBytes: Long, supportsRange: Boolean): Int {
        if (!supportsRange || totalBytes < 256L * 1024L) return 1
        return when {
            totalBytes >= 20L * 1024L * 1024L -> 8
            totalBytes >= 4L * 1024L * 1024L -> 6
            else -> 4
        }
    }

    suspend fun downloadMultiThread(
        url: String,
        cookie: String,
        userAgent: String,
        referer: String,
        targetFile: File,
        totalBytes: Long,
        threadCount: Int,
        existingChunksState: String,
        onProgress: suspend (downloadedBytes: Long, speedBytesPerSec: Long, chunksState: String) -> Unit
    ) = withContext(Dispatchers.IO) {
        targetFile.parentFile?.mkdirs()

        val restoredChunks = parseChunksState(existingChunksState)
        val canResume = restoredChunks.isNotEmpty() &&
            targetFile.exists() &&
            targetFile.length() == totalBytes

        val chunks = if (canResume) {
            restoredChunks
        } else {
            RandomAccessFile(targetFile, "rw").use { raf ->
                raf.setLength(totalBytes)
            }
            createChunks(totalBytes, threadCount)
        }

        val totalDownloaded = AtomicLong(chunks.sumOf { it.downloaded.get() })

        coroutineScope {
            val monitorJob = launch {
                var lastBytes = totalDownloaded.get()
                var lastTime = System.currentTimeMillis()
                while (isActive) {
                    delay(500L)
                    val now = System.currentTimeMillis()
                    val current = totalDownloaded.get()
                    val deltaTimeMs = (now - lastTime).coerceAtLeast(1L)
                    val speed = ((current - lastBytes) * 1000L) / deltaTimeMs
                    lastBytes = current
                    lastTime = now
                    onProgress(current, speed.coerceAtLeast(0L), serializeChunks(chunks))
                }
            }

            try {
                chunks.map { chunk ->
                    async(Dispatchers.IO) {
                        if (!chunk.isFinished) {
                            downloadChunk(
                                url = url,
                                cookie = cookie,
                                userAgent = userAgent,
                                referer = referer,
                                targetFile = targetFile,
                                chunk = chunk,
                                totalDownloaded = totalDownloaded
                            )
                        }
                    }
                }.awaitAll()
            } catch (ce: CancellationException) {
                // Persist exact chunk offsets on pause/cancel before rethrowing
                onProgress(totalDownloaded.get(), 0L, serializeChunks(chunks))
                throw ce
            } finally {
                monitorJob.cancel()
            }

            onProgress(totalDownloaded.get(), 0L, serializeChunks(chunks))
        }
    }

    suspend fun downloadSingleThread(
        url: String,
        cookie: String,
        userAgent: String,
        referer: String,
        targetFile: File,
        onProgress: suspend (downloadedBytes: Long, speedBytesPerSec: Long, chunksState: String) -> Unit
    ) = withContext(Dispatchers.IO) {
        targetFile.parentFile?.mkdirs()
        val request = buildRequest(url, cookie, userAgent, referer).build()

        val call = client.newCall(request)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion {
            call.cancel()
        }
        var downloaded = 0L
        var lastReportBytes = 0L
        var lastReportTime = System.currentTimeMillis()

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Sunucu hatası: HTTP ${response.code}")
                }
                val body = response.body ?: throw IOException("Boş sunucu yanıtı")
                val buffer = ByteArray(64 * 1024)

                body.byteStream().use { input ->
                    FileOutputStream(targetFile).use { output ->
                        while (isActive) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastReportTime >= 500L) {
                                val deltaMs = (now - lastReportTime).coerceAtLeast(1L)
                                val speed = ((downloaded - lastReportBytes) * 1000L) / deltaMs
                                lastReportBytes = downloaded
                                lastReportTime = now
                                onProgress(downloaded, speed.coerceAtLeast(0L), "")
                            }
                        }
                    }
                }
            }
            if (!isActive) throw CancellationException()
            onProgress(downloaded, 0L, "")
        } catch (ce: CancellationException) {
            call.cancel()
            onProgress(downloaded, 0L, "")
            throw ce
        } catch (io: IOException) {
            if (!currentCoroutineContext().isActive) {
                onProgress(downloaded, 0L, "")
                throw CancellationException("İndirme iptal edildi", io)
            }
            throw io
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun downloadChunk(
        url: String,
        cookie: String,
        userAgent: String,
        referer: String,
        targetFile: File,
        chunk: ChunkState,
        totalDownloaded: AtomicLong
    ) = withContext(Dispatchers.IO) {
        val start = chunk.currentOffset
        val end = chunk.endByte
        if (start > end) return@withContext

        val request = buildRequest(url, cookie, userAgent, referer)
            .header("Range", "bytes=$start-$end")
            .build()

        val call = client.newCall(request)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion {
            call.cancel()
        }
        try {
            call.execute().use { response ->
                if (response.code != 206 && response.code != 200) {
                    throw IOException("Parça indirme hatası: HTTP ${response.code}")
                }
                val body = response.body ?: throw IOException("Boş parça yanıtı")
                val buffer = ByteArray(64 * 1024)

                RandomAccessFile(targetFile, "rw").use { raf ->
                    raf.seek(start)
                    body.byteStream().use { input ->
                        while (isActive) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            val remaining = (end - chunk.currentOffset + 1L).coerceAtLeast(0L)
                            if (remaining == 0L) break
                            val toWrite = minOf(read.toLong(), remaining).toInt()
                            raf.write(buffer, 0, toWrite)
                            chunk.downloaded.addAndGet(toWrite.toLong())
                            totalDownloaded.addAndGet(toWrite.toLong())
                        }
                    }
                }
            }
            if (!isActive) throw CancellationException()
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } catch (io: IOException) {
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("Parça indirme iptal edildi", io)
            }
            throw io
        } finally {
            cancelHandle?.dispose()
        }
    }

    private fun buildRequest(
        url: String,
        cookie: String,
        userAgent: String,
        referer: String
    ): Request.Builder {
        return Request.Builder()
            .url(url)
            .apply {
                if (userAgent.isNotBlank()) header("User-Agent", userAgent)
                if (referer.isNotBlank()) header("Referer", referer)
                if (cookie.isNotBlank()) header("Cookie", cookie)
            }
    }

    companion object {
        fun defaultClient(): OkHttpClient {
            val dispatcher = Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 12
            }
            return OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        fun createChunks(totalBytes: Long, threadCount: Int): List<ChunkState> {
            val safeThreads = threadCount.coerceAtLeast(1)
            val chunkSize = totalBytes / safeThreads
            val chunks = mutableListOf<ChunkState>()
            for (i in 0 until safeThreads) {
                val start = i * chunkSize
                val end = if (i == safeThreads - 1) totalBytes - 1L else ((i + 1) * chunkSize) - 1L
                chunks.add(ChunkState(startByte = start, endByte = end, downloaded = AtomicLong(0L)))
            }
            return chunks
        }

        fun serializeChunks(chunks: List<ChunkState>): String =
            chunks.joinToString(";") { "${it.startByte}:${it.endByte}:${it.downloaded.get()}" }

        fun parseChunksState(raw: String): List<ChunkState> {
            if (raw.isBlank()) return emptyList()
            return raw.split(";").mapNotNull { entry ->
                val parts = entry.split(":")
                if (parts.size != 3) return@mapNotNull null
                val start = parts[0].toLongOrNull() ?: return@mapNotNull null
                val end = parts[1].toLongOrNull() ?: return@mapNotNull null
                val downloaded = parts[2].toLongOrNull() ?: return@mapNotNull null
                ChunkState(start, end, AtomicLong(downloaded))
            }
        }

        private fun parseTotalFromContentRange(header: String): Long {
            val slashIdx = header.lastIndexOf('/')
            if (slashIdx == -1) return -1L
            return header.substring(slashIdx + 1).trim().toLongOrNull() ?: -1L
        }
    }
}

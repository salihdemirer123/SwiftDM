package com.idm.mobile.download.ytdlp

import android.content.Context
import android.net.Uri
import android.util.Log
import com.idm.mobile.cookies.CookieBridgeManager
import com.idm.mobile.cookies.ExportedCookieSnapshot
import com.idm.mobile.cookies.SocialPlatform
import com.idm.mobile.download.DownloadFormatting
import com.idm.mobile.ui.i18n.LanguageManager
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class YtDlpAuthRequiredException(
    val platform: SocialPlatform?,
    override val message: String,
    cause: Throwable? = null
) : IOException(message, cause)

data class YtDlpDownloadProgress(
    val percent: Int,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val phase: String,
    val resolvedTitle: String? = null
)

data class YtDlpDownloadResult(
    val outputFile: File,
    val resolvedTitle: String?,
    val mimeType: String,
    val fileExtension: String
)

private data class ParsedFormat(
    val height: Int,
    val ext: String,
    val vcodec: String,
    val acodec: String,
    val fileSize: Long,
    val fileSizeApprox: Long,
    val tbr: Double,
    val abr: Double,
    val directUrl: String,
    val protocol: String,
    val userAgent: String,
    val referer: String,
    val cookie: String
) {
    val hasVideo: Boolean get() = vcodec.isNotBlank() && !vcodec.equals("none", ignoreCase = true)
    val hasAudio: Boolean get() = acodec.isNotBlank() && !acodec.equals("none", ignoreCase = true)
    val isDirectHttpMuxedMp4: Boolean
        get() = hasVideo &&
            hasAudio &&
            ext.equals("mp4", ignoreCase = true) &&
            (protocol.equals("https", ignoreCase = true) || protocol.equals("http", ignoreCase = true)) &&
            (directUrl.startsWith("https://", ignoreCase = true) || directUrl.startsWith("http://", ignoreCase = true))
}

private data class CachedVideoEntry(
    val result: YtDlpVideoResult,
    val cachedAtMs: Long
)

object YtDlpManager {

    private const val TAG = "YtDlpManager"
    private const val PREFS_NAME = "idm_mobile_prefs"
    private const val KEY_LAST_UPDATE_CHECK_MS = "ytdlp_last_update_check_ms"
    private const val UPDATE_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L // 24 hours
    private const val CACHE_MAX_AGE_MS = 10 * 60 * 1000L // 10 minutes
    private const val MAX_RAM_CACHE_ENTRIES = 20

    private val initMutex = Mutex()
    private val updateMutex = Mutex()
    private val activeExecutions = AtomicInteger(0)
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var initialized = false
    @Volatile
    private var autoUpdateCheckedThisSession = false

    // RAM cache + in-flight coalescing so pre-fetch and UI clicks share a single yt-dlp extraction
    private val ramCache = ConcurrentHashMap<String, CachedVideoEntry>()
    private val inFlightFetches = ConcurrentHashMap<String, Deferred<YtDlpVideoResult>>()
    @Volatile
    private var activeBackgroundPrefetchKey: String? = null

    private val SPEED_REGEX = Regex("""at\s+([\d.]+)\s*(K|M|G)?i?B/s""", RegexOption.IGNORE_CASE)
    private val TOTAL_SIZE_REGEX = Regex("""of\s+~?\s*([\d.]+)\s*(K|M|G)?i?B""", RegexOption.IGNORE_CASE)
    private val FORMAT_SUFFIX_REGEX = Regex("""\.f\d+$""")

    private val AUTH_ERROR_MARKERS = listOf(
        "log in for access",
        "not be comfortable for some audiences",
        "sign in",
        "--cookies",
        "cookies-from-browser",
        "18 years",
        "age-restricted",
        "confirm your age",
        "not a bot",
        "login required",
        "authentication required",
        "inappropriate for some users",
        "rate-limit reached or login required",
        "requested content is not available",
        "private video",
        "members-only"
    )

    fun isAuthRequiredError(rawMessage: String?): Boolean {
        if (rawMessage.isNullOrBlank()) return false
        val lower = rawMessage.lowercase(Locale.ROOT)
        return AUTH_ERROR_MARKERS.any { lower.contains(it) }
    }

    fun isBotBlockedError(rawMessage: String?): Boolean {
        if (rawMessage.isNullOrBlank()) return false
        val lower = rawMessage.lowercase(Locale.ROOT)
        return lower.contains("status code 0") ||
            lower.contains("impersonat") ||
            lower.contains("unable to extract webpage video data") ||
            lower.contains("blocked by") ||
            lower.contains("bot koruması") ||
            lower.contains("anti-bot blocked")
    }

    /**
     * Initializes YoutubeDL & FFmpeg off the main thread and checks for yt-dlp updates at most
     * once every 24 hours (avoiding GitHub API rate-limits), synchronized so it never collides
     * with active yt-dlp downloads or extractions.
     */
    fun prewarmAndAutoUpdateAsync(context: Context) {
        val appContext = context.applicationContext
        backgroundScope.launch {
            runCatching {
                ensureInitialized(appContext)
                if (autoUpdateCheckedThisSession) return@launch
                autoUpdateCheckedThisSession = true

                val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val lastCheckMs = prefs.getLong(KEY_LAST_UPDATE_CHECK_MS, 0L)
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastCheckMs < UPDATE_CHECK_INTERVAL_MS) {
                    Log.d(TAG, "Skipping yt-dlp auto-update (last checked ${(nowMs - lastCheckMs) / 3600000L}h ago)")
                    return@launch
                }

                // Never update binary while an active yt-dlp download/extraction is running
                if (activeExecutions.get() > 0) {
                    autoUpdateCheckedThisSession = false
                    Log.d(TAG, "Deferring yt-dlp auto-update while ${activeExecutions.get()} task(s) active")
                    return@launch
                }

                updateMutex.withLock {
                    if (activeExecutions.get() > 0) {
                        autoUpdateCheckedThisSession = false
                        return@withLock
                    }
                    val status = YoutubeDL.getInstance().updateYoutubeDL(
                        appContext,
                        YoutubeDL.UpdateChannel._STABLE
                    )
                    prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_MS, System.currentTimeMillis()).apply()
                    val ver = YoutubeDL.version(appContext).orEmpty()
                    Log.i(TAG, "24h background yt-dlp auto-update: $status (version=$ver)")
                }
            }.onFailure {
                Log.w(TAG, "Silent startup yt-dlp init/update skipped: ${it.message}")
            }
        }
    }

    fun prewarmAsync(context: Context) {
        if (initialized) return
        val appContext = context.applicationContext
        backgroundScope.launch {
            runCatching { ensureInitialized(appContext) }
                .onFailure { Log.e(TAG, "Background yt-dlp prewarm failed", it) }
        }
    }

    suspend fun ensureInitialized(context: Context) {
        if (initialized) return
        initMutex.withLock {
            if (initialized) return
            withContext(Dispatchers.IO) {
                val appContext = context.applicationContext
                YoutubeDL.getInstance().init(appContext)
                FFmpeg.getInstance().init(appContext)
                initialized = true
                Log.i(TAG, "YoutubeDL & FFmpeg initialized. Version: ${YoutubeDL.version(appContext)}")
            }
        }
    }

    fun normalizeUrlKey(url: String): String {
        val trimmed = url.trim().substringBefore('#')
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return trimmed
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        val path = uri.path.orEmpty()

        // Normalize YouTube watch URLs (strip Mix/Playlist & timestamp params so cache always hits!)
        if ((host == "youtube.com" || host.endsWith(".youtube.com")) && path.startsWith("/watch")) {
            val videoId = uri.getQueryParameter("v")
            if (!videoId.isNullOrBlank()) {
                return "https://www.youtube.com/watch?v=$videoId"
            }
        }
        if (host == "youtu.be" && path.length > 1) {
            val videoId = path.trim('/').substringBefore('/')
            if (videoId.isNotBlank()) {
                return "https://www.youtube.com/watch?v=$videoId"
            }
        }
        return trimmed
    }

    fun getCachedResult(url: String): YtDlpVideoResult? {
        val key = normalizeUrlKey(url)
        val entry = ramCache[key] ?: return null
        if (System.currentTimeMillis() - entry.cachedAtMs > CACHE_MAX_AGE_MS) {
            ramCache.remove(key)
            return null
        }
        return entry.result
    }

    /**
     * Starts a cancellable background pre-fetch when the browser opens a video/shorts page.
     * If the user navigates to another page before it completes, cancels the stale extraction immediately.
     */
    fun prefetchInBackground(context: Context, url: String) {
        val key = normalizeUrlKey(url)
        if (getCachedResult(key) != null) return
        if (inFlightFetches[key]?.isActive == true) {
            activeBackgroundPrefetchKey = key
            return
        }

        // Cancel any previous page's background pre-fetch so CPU/network focus on the current page
        val previousKey = activeBackgroundPrefetchKey
        if (previousKey != null && previousKey != key) {
            inFlightFetches.remove(previousKey)?.cancel()
        }

        activeBackgroundPrefetchKey = key
        val appContext = context.applicationContext
        val deferred = startOrGetInFlightFetch(appContext, key)
        // Consume exceptions silently for background pre-fetch
        backgroundScope.launch {
            runCatching { deferred.await() }
                .onSuccess { Log.i(TAG, "Background pre-fetch ready for $key") }
                .onFailure { err ->
                    if (err !is CancellationException) {
                        Log.d(TAG, "Background pre-fetch skipped for $key: ${err.message}")
                    }
                }
        }
    }

    fun cancelBackgroundPrefetch() {
        val key = activeBackgroundPrefetchKey ?: return
        activeBackgroundPrefetchKey = null
        inFlightFetches.remove(key)?.cancel()
    }

    suspend fun getVersion(context: Context): String = withContext(Dispatchers.IO) {
        runCatching {
            ensureInitialized(context)
            YoutubeDL.version(context.applicationContext).orEmpty()
        }.getOrDefault("")
    }

    suspend fun updateEngine(context: Context): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val s = LanguageManager.strings(context)
        try {
            ensureInitialized(context)
            val appContext = context.applicationContext
            val status = YoutubeDL.getInstance().updateYoutubeDL(
                appContext,
                YoutubeDL.UpdateChannel._STABLE
            )
            val ver = YoutubeDL.version(appContext).orEmpty()
            val verSuffix = if (ver.isNotBlank()) " ($ver)" else ""
            when (status) {
                YoutubeDL.UpdateStatus.DONE ->
                    true to s.ytDlpUpdatedMsg(verSuffix)
                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE ->
                    true to s.ytDlpUpToDateMsg(verSuffix)
                null ->
                    true to s.ytDlpCheckDoneMsg(verSuffix)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update yt-dlp", e)
            false to s.ytDlpUpdateErrMsg(e.message ?: s.unknown)
        }
    }

    /**
     * Returns immediately from RAM cache if pre-fetched, joins an active in-flight pre-fetch if running,
     * or starts a single new extraction with --no-playlist, --force-ipv4, --no-warnings.
     */
    suspend fun fetchVideoInfo(context: Context, url: String): YtDlpVideoResult {
        val key = normalizeUrlKey(url)
        getCachedResult(key)?.let { cached ->
            Log.i(TAG, "RAM cache hit for $key (0ms)")
            return cached
        }
        val deferred = startOrGetInFlightFetch(context.applicationContext, key)
        return deferred.await()
    }

    private fun startOrGetInFlightFetch(appContext: Context, normalizedUrl: String): Deferred<YtDlpVideoResult> {
        inFlightFetches[normalizedUrl]?.let { existing ->
            if (existing.isActive) return existing
        }

        val deferred = backgroundScope.async(Dispatchers.IO) {
            try {
                executeFetchVideoInfo(appContext, normalizedUrl)
            } finally {
                inFlightFetches.remove(normalizedUrl)
            }
        }
        inFlightFetches[normalizedUrl] = deferred
        return deferred
    }

    fun isYouTubeUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return lower.contains("youtube.com") || lower.contains("youtu.be")
    }

    private suspend fun executeFetchVideoInfo(context: Context, normalizedUrl: String): YtDlpVideoResult {
        // Hybrid YouTube Fast-Path: try NewPipeExtractor first (~1-2s, zero QuickJS!)
        if (isYouTubeUrl(normalizedUrl)) {
            try {
                val npResult = NewPipeYouTubeExtractor.extractYouTubeInfo(normalizedUrl)
                cacheResultInRam(normalizedUrl, npResult)
                return npResult
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "NewPipe YouTube fast-path failed (${e.message}), falling back to yt-dlp")
            }
        }

        ensureInitialized(context)
        val startTime = System.currentTimeMillis()
        val jsonText = try {
            // Always try anonymous (cookie-free) first to avoid risking account restrictions
            runDumpSingleJson(context, normalizedUrl, cookieSnapshot = null)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (!isAuthRequiredError(e.message)) {
                throw e
            }
            val platform = SocialPlatform.fromUrl(normalizedUrl)
            val snapshot = if (platform != null) {
                CookieBridgeManager.exportTempCookiesIfLoggedIn(context, platform)
            } else {
                null
            }
            if (snapshot == null) {
                val s = LanguageManager.strings(context)
                throw YtDlpAuthRequiredException(platform, s.authRequiredError, e)
            }
            try {
                Log.i(TAG, "Auth error during fetchVideoInfo for ${platform?.displayName}; retrying with live cookies (${snapshot.cookieCount})")
                runDumpSingleJson(context, normalizedUrl, cookieSnapshot = snapshot)
            } catch (ce2: CancellationException) {
                throw ce2
            } catch (e2: Exception) {
                if (isAuthRequiredError(e2.message)) {
                    val s = LanguageManager.strings(context)
                    throw YtDlpAuthRequiredException(platform, s.authRequiredError, e2)
                }
                throw e2
            } finally {
                snapshot.cookieFile.delete()
            }
        }

        val root = extractJsonObject(jsonText)
        // Persist info.json on disk so subsequent download uses --load-info-json (zero double extraction!)
        saveCachedInfoJson(context, normalizedUrl, root.toString())

        val title = root.optString("title", "").trim().ifBlank { "Video" }
        val uploader = root.optString("uploader", "").ifBlank {
            root.optString("channel", "")
        }.trim()
        val durationSec = root.optDouble("duration", 0.0).toLong().coerceAtLeast(0L)
        val formats = parseFormatsArray(root.optJSONArray("formats"))

        val bestAudioBytes = findBestAudioSizeBytes(formats, durationSec)
        val options = buildFormatOptions(formats, durationSec, bestAudioBytes)

        val result = YtDlpVideoResult(
            sourceUrl = normalizedUrl,
            title = title,
            uploader = uploader,
            durationSec = durationSec,
            options = options
        )

        cacheResultInRam(normalizedUrl, result)

        val elapsed = System.currentTimeMillis() - startTime
        Log.i(TAG, "fetchVideoInfo succeeded in ${elapsed}ms for $normalizedUrl (${options.size} options)")
        return result
    }

    private suspend fun runDumpSingleJson(
        context: Context,
        normalizedUrl: String,
        cookieSnapshot: ExportedCookieSnapshot?
    ): String {
        // Wait if a background 24h update is currently swapping yt-dlp files
        updateMutex.withLock { /* barrier only */ }
        activeExecutions.incrementAndGet()
        val processId = "info_${UUID.randomUUID()}"
        val ytdlpCacheDir = File(context.cacheDir, "ytdlp_cache").apply { mkdirs() }

        val request = YoutubeDLRequest(normalizedUrl).apply {
            addOption("--dump-single-json")
            addOption("--no-playlist")
            addOption("--force-ipv4")
            addOption("--no-warnings")
            addOption("--no-check-certificates")
            addOption("--socket-timeout", "20")
            addOption("--cache-dir", ytdlpCacheDir.absolutePath)
            if (cookieSnapshot != null) {
                addOption("--cookies", cookieSnapshot.cookieFile.absolutePath)
                // TikTok's yt-dlp web extractor expects a desktop UA; overriding it with Android Mobile UA
                // causes TikTok to serve a stripped mobile shell (status code 0). Keep GeckoView UA for others.
                val isTikTok = SocialPlatform.fromUrl(normalizedUrl) == SocialPlatform.TIKTOK
                if (!isTikTok && cookieSnapshot.userAgent.isNotBlank()) {
                    addOption("--user-agent", cookieSnapshot.userAgent)
                }
            }
        }

        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion {
            runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        }

        return try {
            val response = YoutubeDL.getInstance().execute(request, processId, null)
            val out = response.out.orEmpty()
            if (out.isBlank()) {
                throw IOException(response.err.take(300).ifBlank { "Empty yt-dlp response" })
            }
            out
        } catch (ce: CancellationException) {
            runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
            throw ce
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("Extraction cancelled", e)
            }
            throw e
        } finally {
            cancelHandle?.dispose()
            activeExecutions.decrementAndGet()
        }
    }

    private fun cacheResultInRam(normalizedUrl: String, result: YtDlpVideoResult) {
        if (ramCache.size >= MAX_RAM_CACHE_ENTRIES) {
            val oldestKey = ramCache.entries.minByOrNull { it.value.cachedAtMs }?.key
            if (oldestKey != null) ramCache.remove(oldestKey)
        }
        ramCache[normalizedUrl] = CachedVideoEntry(result, System.currentTimeMillis())
    }

    /**
     * Downloads video/audio in background using --load-info-json when cached (eliminating double extraction!),
     * with --no-playlist, --force-ipv4, --no-warnings, real title discovery, and unified progress.
     */
    suspend fun download(
        context: Context,
        url: String,
        formatSelector: String,
        audioFormat: String,
        workDir: File,
        processId: String,
        onProgress: (YtDlpDownloadProgress) -> Unit
    ): YtDlpDownloadResult = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        workDir.mkdirs()

        val normalizedUrl = normalizeUrlKey(url)
        val cachedInfoFile = getFreshCachedInfoJson(context, normalizedUrl)

        if (cachedInfoFile != null) {
            try {
                return@withContext executeDownloadRequest(
                    context = context,
                    normalizedUrl = normalizedUrl,
                    cachedInfoFile = cachedInfoFile,
                    cookieSnapshot = null,
                    formatSelector = formatSelector,
                    audioFormat = audioFormat,
                    workDir = workDir,
                    processId = processId,
                    onProgress = onProgress
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (!currentCoroutineContext().isActive) throw CancellationException("İndirme durduruldu", e)
                Log.w(TAG, "--load-info-json failed (${e.message}), removing stale cache and retrying fresh")
                cachedInfoFile.delete()
                ramCache.remove(normalizedUrl)
            }
        }

        // Anonymous-first attempt (zero cookie risk by default)
        try {
            return@withContext executeDownloadRequest(
                context = context,
                normalizedUrl = normalizedUrl,
                cachedInfoFile = null,
                cookieSnapshot = null,
                formatSelector = formatSelector,
                audioFormat = audioFormat,
                workDir = workDir,
                processId = "${processId}_fresh",
                onProgress = onProgress
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive) throw CancellationException("İndirme durduruldu", e)
            if (!isAuthRequiredError(e.message)) {
                throw e
            }

            // Smart Auth Fallback: check live GeckoView session for this platform
            val platform = SocialPlatform.fromUrl(normalizedUrl)
            val snapshot = if (platform != null) {
                CookieBridgeManager.exportTempCookiesIfLoggedIn(context, platform)
            } else {
                null
            }
            if (snapshot == null) {
                val s = LanguageManager.strings(context)
                throw YtDlpAuthRequiredException(platform, s.authRequiredError, e)
            }

            try {
                Log.i(TAG, "Auth error during download for ${platform?.displayName}; retrying silently with live cookies (${snapshot.cookieCount})")
                val s = LanguageManager.strings(context)
                onProgress(
                    YtDlpDownloadProgress(
                        percent = 0,
                        downloadedBytes = 0L,
                        totalBytes = -1L,
                        speedBytesPerSec = 0L,
                        phase = s.retryingWithCookies
                    )
                )
                return@withContext executeDownloadRequest(
                    context = context,
                    normalizedUrl = normalizedUrl,
                    cachedInfoFile = null,
                    cookieSnapshot = snapshot,
                    formatSelector = formatSelector,
                    audioFormat = audioFormat,
                    workDir = workDir,
                    processId = "${processId}_auth",
                    onProgress = onProgress
                )
            } catch (ce2: CancellationException) {
                throw ce2
            } catch (e2: Exception) {
                if (!currentCoroutineContext().isActive) throw CancellationException("İndirme durduruldu", e2)
                if (isAuthRequiredError(e2.message)) {
                    val s = LanguageManager.strings(context)
                    throw YtDlpAuthRequiredException(platform, s.authRequiredError, e2)
                }
                throw e2
            } finally {
                // Always wipe temporary cookies.txt photocopy immediately; GeckoView session stays untouched
                snapshot.cookieFile.delete()
            }
        }
    }

    private suspend fun executeDownloadRequest(
        context: Context,
        normalizedUrl: String,
        cachedInfoFile: File?,
        cookieSnapshot: ExportedCookieSnapshot?,
        formatSelector: String,
        audioFormat: String,
        workDir: File,
        processId: String,
        onProgress: (YtDlpDownloadProgress) -> Unit
    ): YtDlpDownloadResult {
        updateMutex.withLock { /* wait if 24h update is in progress */ }
        activeExecutions.incrementAndGet()
        val isAudioOnly = audioFormat.isNotBlank()
        val outputTemplate = File(workDir, "%(title).75s.%(ext)s").absolutePath
        val ytdlpCacheDir = File(context.cacheDir, "ytdlp_cache").apply { mkdirs() }

        val request = if (cachedInfoFile != null) {
            Log.i(TAG, "Reusing cached info.json (--load-info-json) for zero double-extraction")
            YoutubeDLRequest(emptyList()).apply {
                addOption("--load-info-json", cachedInfoFile.absolutePath)
            }
        } else {
            YoutubeDLRequest(normalizedUrl)
        }.apply {
            addOption("--no-playlist")
            addOption("--force-ipv4")
            addOption("--no-warnings")
            addOption("--concurrent-fragments", "6")
            addOption("--continue")
            addOption("--no-mtime")
            addOption("--no-check-certificates")
            addOption("--socket-timeout", "25")
            addOption("--cache-dir", ytdlpCacheDir.absolutePath)
            if (cookieSnapshot != null) {
                addOption("--cookies", cookieSnapshot.cookieFile.absolutePath)
                // TikTok's yt-dlp web extractor expects a desktop UA; overriding it with Android Mobile UA
                // causes TikTok to serve a stripped mobile shell (status code 0). Keep GeckoView UA for others.
                val isTikTok = SocialPlatform.fromUrl(normalizedUrl) == SocialPlatform.TIKTOK
                if (!isTikTok && cookieSnapshot.userAgent.isNotBlank()) {
                    addOption("--user-agent", cookieSnapshot.userAgent)
                }
            }
            addOption("-o", outputTemplate)
            if (isAudioOnly) {
                addOption("-f", formatSelector.ifBlank { "bestaudio/best" })
                addOption("-x")
                addOption("--audio-format", audioFormat)
                addOption("--audio-quality", "0")
            } else {
                addOption("-f", formatSelector.ifBlank { "bestvideo+bestaudio/best" })
                addOption("--merge-output-format", "mp4")
            }
        }

        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion {
            runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        }

        val expectsTwoStreams = !isAudioOnly && formatSelector.contains("+")
        var streamIndex = 0
        var highestOverallPercent = 0
        var lastTotalBytes = -1L
        var lastSpeedBytes = 0L
        var lastReportTime = 0L
        var discoveredTitle: String? = null

        try {
            YoutubeDL.getInstance().execute(request, processId) { progress, _, line ->
                val text = line.orEmpty()
                val now = System.currentTimeMillis()

                if (text.contains("[download] Destination:", ignoreCase = true)) {
                    streamIndex++
                    lastTotalBytes = -1L
                    val destPath = text.substringAfter("Destination:", "").trim()
                    if (discoveredTitle == null && destPath.isNotBlank()) {
                        discoveredTitle = extractCleanTitleFromPath(destPath)
                    }
                } else if (text.contains("[Merger] Merging formats into", ignoreCase = true)) {
                    val quoted = text.substringAfter("into \"", "").substringBeforeLast("\"")
                    if (quoted.isNotBlank()) {
                        discoveredTitle = extractCleanTitleFromPath(quoted)
                    }
                }

                val isMerging = text.contains("[Merger]", ignoreCase = true) ||
                    text.contains("Merging formats", ignoreCase = true) ||
                    text.contains("[Fixup", ignoreCase = true)
                val isExtractingAudio = text.contains("[ExtractAudio]", ignoreCase = true)

                parseSizeToBytes(text, TOTAL_SIZE_REGEX)?.let { parsedTotal ->
                    if (parsedTotal > 0L) lastTotalBytes = parsedTotal
                }
                parseSizeToBytes(text, SPEED_REGEX)?.let { parsedSpeed ->
                    lastSpeedBytes = parsedSpeed
                }

                val isPhaseTransition = isMerging || isExtractingAudio ||
                    text.contains("[download] Destination:", ignoreCase = true)

                if (isPhaseTransition || now - lastReportTime >= 350L || progress >= 99.5f) {
                    lastReportTime = now
                    val rawPct = if (progress >= 0f) progress.coerceIn(0f, 100f) else -1f

                    val mappedPct = when {
                        isExtractingAudio -> 95
                        isMerging -> 97
                        rawPct < 0f -> highestOverallPercent
                        isAudioOnly -> (rawPct * 0.90f).toInt()
                        expectsTwoStreams && streamIndex <= 1 -> (rawPct * 0.82f).toInt()
                        expectsTwoStreams && streamIndex >= 2 -> 82 + (rawPct * 0.13f).toInt()
                        else -> (rawPct * 0.95f).toInt()
                    }.coerceIn(0, 99)

                    if (mappedPct > highestOverallPercent) {
                        highestOverallPercent = mappedPct
                    }

                    val downloadedBytes = if (lastTotalBytes > 0L && rawPct >= 0f) {
                        (lastTotalBytes * rawPct.toLong()) / 100L
                    } else {
                        0L
                    }

                    val s = LanguageManager.strings(context)
                    val phase = when {
                        isExtractingAudio -> s.phaseConvertingAudio
                        isMerging -> s.phaseMergingVideoAudio
                        isAudioOnly -> s.phaseDownloadingAudio
                        expectsTwoStreams && streamIndex >= 2 -> s.phaseDownloadingAudio
                        expectsTwoStreams -> s.phaseDownloadingVideo
                        else -> s.phaseDownloading
                    }

                    onProgress(
                        YtDlpDownloadProgress(
                            percent = highestOverallPercent,
                            downloadedBytes = downloadedBytes,
                            totalBytes = lastTotalBytes,
                            speedBytesPerSec = if (isMerging || isExtractingAudio) 0L else lastSpeedBytes,
                            phase = phase,
                            resolvedTitle = discoveredTitle
                        )
                    )
                }
            }
        } catch (ce: CancellationException) {
            runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
            throw ce
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("yt-dlp indirmesi durduruldu", e)
            }
            throw e
        } finally {
            cancelHandle?.dispose()
            activeExecutions.decrementAndGet()
        }

        if (!currentCoroutineContext().isActive) {
            throw CancellationException("yt-dlp indirmesi durduruldu")
        }

        val finalFile = findFinalOutputFile(workDir, preferredExt = if (isAudioOnly) audioFormat else "mp4")
            ?: throw IOException("İndirilen çıktı dosyası bulunamadı")

        val finalTitle = discoveredTitle ?: extractCleanTitleFromPath(finalFile.name)
        val ext = finalFile.extension.lowercase(Locale.ROOT).ifBlank {
            if (isAudioOnly) audioFormat else "mp4"
        }
        val mime = when (ext) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "opus", "ogg" -> "audio/ogg"
            "webm" -> if (isAudioOnly) "audio/webm" else "video/webm"
            "mkv" -> "video/x-matroska"
            else -> "video/mp4"
        }

        return YtDlpDownloadResult(
            outputFile = finalFile,
            resolvedTitle = finalTitle,
            mimeType = mime,
            fileExtension = ext
        )
    }

    private fun infoCacheFile(context: Context, normalizedUrl: String): File {
        val dir = File(context.cacheDir, "ytdlp_info_cache").apply { mkdirs() }
        val key = normalizedUrl.hashCode().toUInt().toString(16)
        return File(dir, "info_$key.json")
    }

    private fun saveCachedInfoJson(context: Context, normalizedUrl: String, json: String) {
        runCatching {
            infoCacheFile(context, normalizedUrl).writeText(json)
        }
    }

    private fun getFreshCachedInfoJson(context: Context, normalizedUrl: String): File? {
        val file = infoCacheFile(context, normalizedUrl)
        if (!file.exists() || file.length() <= 0L) return null
        val ageMs = System.currentTimeMillis() - file.lastModified()
        return if (ageMs in 0..CACHE_MAX_AGE_MS) file else null
    }

    private fun extractCleanTitleFromPath(path: String): String? {
        val fileName = path.substringAfterLast('/').substringAfterLast('\\')
        val withoutExt = fileName.substringBeforeLast('.', fileName)
        val withoutFormatCode = FORMAT_SUFFIX_REGEX.replace(withoutExt, "")
        val cleaned = withoutFormatCode
            .replace(Regex("[^\\p{L}\\p{N}._\\- ]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(75)
        return cleaned.takeIf { it.isNotBlank() && !it.equals("output", ignoreCase = true) }
    }

    private fun extractJsonObject(raw: String): JSONObject {
        val trimmed = raw.trim()
        val firstBrace = trimmed.indexOf('{')
        val lastBrace = trimmed.lastIndexOf('}')
        if (firstBrace == -1 || lastBrace <= firstBrace) {
            throw IOException("Geçersiz video bilgi yanıtı")
        }
        return JSONObject(trimmed.substring(firstBrace, lastBrace + 1))
    }

    private fun parseFormatsArray(array: JSONArray?): List<ParsedFormat> {
        if (array == null) return emptyList()
        val list = ArrayList<ParsedFormat>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val headersObj = obj.optJSONObject("http_headers")
            list.add(
                ParsedFormat(
                    height = obj.optInt("height", 0),
                    ext = obj.optString("ext", ""),
                    vcodec = obj.optString("vcodec", ""),
                    acodec = obj.optString("acodec", ""),
                    fileSize = obj.optLong("filesize", -1L),
                    fileSizeApprox = obj.optLong("filesize_approx", -1L),
                    tbr = obj.optDouble("tbr", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                    abr = obj.optDouble("abr", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                    directUrl = obj.optString("url", ""),
                    protocol = obj.optString("protocol", ""),
                    userAgent = headersObj?.optString("User-Agent", "").orEmpty(),
                    referer = headersObj?.optString("Referer", "").orEmpty(),
                    cookie = headersObj?.optString("Cookie", "").orEmpty()
                )
            )
        }
        return list
    }

    private fun buildFormatOptions(
        formats: List<ParsedFormat>,
        durationSec: Long,
        bestAudioBytes: Long
    ): List<YtDlpFormatOption> {
        val options = mutableListOf<YtDlpFormatOption>()

        val standardHeights = listOf(2160, 1440, 1080, 720, 480, 360, 240, 144)
        val availableHeights = formats
            .filter { it.height > 0 && it.hasVideo }
            .map { it.height }
            .distinct()
            .sortedDescending()

        val selectedHeights = if (availableHeights.isNotEmpty()) {
            val buckets = linkedMapOf<Int, Int>()
            for (h in availableHeights) {
                val nearestStandard = standardHeights.firstOrNull { kotlin.math.abs(it - h) <= 30 } ?: h
                if (!buckets.containsKey(nearestStandard)) {
                    buckets[nearestStandard] = h
                }
            }
            buckets.entries.sortedByDescending { it.key }.take(7)
        } else {
            emptyList()
        }

        for ((displayHeight, actualHeight) in selectedHeights) {
            val matching = formats.filter { it.height == actualHeight && it.hasVideo }
            // Prefer muxed direct MP4 (fast OkHttp multi-thread download!) when same height exists
            val bestCandidate = matching
                .sortedWith(
                    compareByDescending<ParsedFormat> { it.isDirectHttpMuxedMp4 }
                        .thenByDescending { it.ext.equals("mp4", ignoreCase = true) }
                        .thenByDescending { it.tbr }
                )
                .firstOrNull()

            val estVideoBytes = estimateFormatBytes(bestCandidate, durationSec)
            val totalEstBytes = when {
                estVideoBytes > 0L && bestCandidate?.hasAudio == true -> estVideoBytes
                estVideoBytes > 0L && bestAudioBytes > 0L -> estVideoBytes + bestAudioBytes
                estVideoBytes > 0L -> estVideoBytes
                else -> -1L
            }

            val sizeText = if (totalEstBytes > 0L) "~${DownloadFormatting.formatBytes(totalEstBytes)}" else ""
            val selector = buildVideoFormatSelector(actualHeight)

            val label = when {
                displayHeight >= 2160 -> "4K (2160p) MP4"
                displayHeight >= 1440 -> "2K (1440p) MP4"
                else -> "${displayHeight}p MP4"
            }

            val canUseDirectOkHttp = bestCandidate?.isDirectHttpMuxedMp4 == true
            options.add(
                YtDlpFormatOption(
                    id = "video_$actualHeight",
                    formatSelector = selector,
                    label = label,
                    sizeLabel = sizeText,
                    isAudioOnly = false,
                    audioFormat = "",
                    extension = "mp4",
                    estimatedBytes = totalEstBytes,
                    directUrl = if (canUseDirectOkHttp) bestCandidate.directUrl else "",
                    directUserAgent = if (canUseDirectOkHttp) bestCandidate.userAgent else "",
                    directReferer = if (canUseDirectOkHttp) bestCandidate.referer else "",
                    directCookie = if (canUseDirectOkHttp) bestCandidate.cookie else ""
                )
            )
        }

        val s = LanguageManager.strings()
        if (options.isEmpty()) {
            options.add(
                YtDlpFormatOption(
                    id = "video_best",
                    formatSelector = "bestvideo+bestaudio/best",
                    label = s.bestQualityMp4,
                    sizeLabel = "",
                    isAudioOnly = false,
                    audioFormat = "",
                    extension = "mp4"
                )
            )
        }

        val audioSizeText = if (bestAudioBytes > 0L) "~${DownloadFormatting.formatBytes(bestAudioBytes)}" else ""
        options.add(
            YtDlpFormatOption(
                id = "audio_m4a",
                formatSelector = "bestaudio[ext=m4a]/bestaudio/best",
                label = s.audioOnlyM4a,
                sizeLabel = audioSizeText,
                isAudioOnly = true,
                audioFormat = "m4a",
                extension = "m4a",
                estimatedBytes = bestAudioBytes
            )
        )
        options.add(
            YtDlpFormatOption(
                id = "audio_mp3",
                formatSelector = "bestaudio/best",
                label = s.audioOnlyMp3,
                sizeLabel = audioSizeText,
                isAudioOnly = true,
                audioFormat = "mp3",
                extension = "mp3",
                estimatedBytes = bestAudioBytes
            )
        )

        return options
    }

    fun buildVideoFormatSelector(maxHeight: Int?): String {
        if (maxHeight == null || maxHeight <= 0) {
            return "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best"
        }
        return "bestvideo[height<=$maxHeight][ext=mp4]+bestaudio[ext=m4a]/" +
            "bestvideo[height<=$maxHeight]+bestaudio/" +
            "best[height<=$maxHeight][ext=mp4]/" +
            "best[height<=$maxHeight]/best"
    }

    private fun findBestAudioSizeBytes(formats: List<ParsedFormat>, durationSec: Long): Long {
        val audioOnly = formats
            .filter { !it.hasVideo && it.hasAudio }
            .sortedByDescending { it.abr }
            .firstOrNull()
        return estimateFormatBytes(audioOnly, durationSec)
    }

    private fun estimateFormatBytes(format: ParsedFormat?, durationSec: Long): Long {
        if (format == null) return -1L
        if (format.fileSize > 0L) return format.fileSize
        if (format.fileSizeApprox > 0L) return format.fileSizeApprox
        val kbps = when {
            format.tbr > 0.0 -> format.tbr
            format.abr > 0.0 -> format.abr
            else -> 0.0
        }
        if (kbps > 0.0 && durationSec > 0L) {
            return ((kbps * 1000.0 / 8.0) * durationSec).toLong()
        }
        return -1L
    }

    private fun parseSizeToBytes(line: String, regex: Regex): Long? {
        val match = regex.find(line) ?: return null
        val value = match.groupValues[1].toDoubleOrNull() ?: return null
        val unit = match.groupValues[2].uppercase(Locale.ROOT)
        val multiplier = when (unit) {
            "K" -> 1024.0
            "M" -> 1024.0 * 1024.0
            "G" -> 1024.0 * 1024.0 * 1024.0
            else -> 1.0
        }
        return (value * multiplier).toLong()
    }

    private fun findFinalOutputFile(workDir: File, preferredExt: String): File? {
        val candidates = workDir.listFiles()
            ?.filter { file ->
                file.isFile &&
                    file.length() > 0L &&
                    !file.name.endsWith(".part", ignoreCase = true) &&
                    !file.name.endsWith(".ytdl", ignoreCase = true) &&
                    !file.name.endsWith(".tmp", ignoreCase = true)
            }
            .orEmpty()

        return candidates.firstOrNull { it.extension.equals(preferredExt, ignoreCase = true) }
            ?: candidates.maxByOrNull { it.length() }
    }
}

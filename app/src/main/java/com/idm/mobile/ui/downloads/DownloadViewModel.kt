package com.idm.mobile.ui.downloads

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.idm.mobile.cookies.SocialPlatform
import com.idm.mobile.download.AppDatabase
import com.idm.mobile.download.DownloadEntity
import com.idm.mobile.download.DownloadForegroundService
import com.idm.mobile.download.DownloadFormatting
import com.idm.mobile.download.DownloadStatus
import com.idm.mobile.download.MultiThreadDownloadEngine
import com.idm.mobile.download.hls.HlsPlaylist
import com.idm.mobile.download.hls.HlsPlaylistParser
import com.idm.mobile.download.hls.HlsVariant
import com.idm.mobile.download.ytdlp.YtDlpAuthRequiredException
import com.idm.mobile.download.ytdlp.YtDlpFormatOption
import com.idm.mobile.download.ytdlp.YtDlpManager
import com.idm.mobile.download.ytdlp.YtDlpVideoResult
import com.idm.mobile.media.CapturedMedia
import com.idm.mobile.ui.i18n.LanguageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

sealed class HlsInspectionState {
    data object Idle : HlsInspectionState()
    data class Loading(val media: CapturedMedia) : HlsInspectionState()
    data class MasterSelection(
        val media: CapturedMedia,
        val variants: List<HlsVariant>
    ) : HlsInspectionState()
    data class Error(val message: String) : HlsInspectionState()
}

sealed class YtDlpSheetState {
    data object Idle : YtDlpSheetState()
    data class QuickPicker(
        val url: String,
        val isAnalyzingInBackground: Boolean = false
    ) : YtDlpSheetState()
    data class Loading(val url: String) : YtDlpSheetState()
    data class Ready(val result: YtDlpVideoResult) : YtDlpSheetState()
    data class Error(
        val url: String,
        val message: String,
        val authPlatform: SocialPlatform? = null
    ) : YtDlpSheetState()
}

sealed class YtDlpUpdateState {
    data object Idle : YtDlpUpdateState()
    data object Updating : YtDlpUpdateState()
    data class Finished(val success: Boolean, val message: String) : YtDlpUpdateState()
}

class DownloadViewModel(application: Application) : AndroidViewModel(application) {

    private val dao = AppDatabase.getInstance(application).downloadDao()
    private val hlsParser = HlsPlaylistParser(MultiThreadDownloadEngine.defaultClient())
    private var inspectJob: Job? = null
    private var ytDlpInspectJob: Job? = null

    private val _hlsInspectionState = MutableStateFlow<HlsInspectionState>(HlsInspectionState.Idle)
    val hlsInspectionState: StateFlow<HlsInspectionState> = _hlsInspectionState.asStateFlow()

    private val _ytDlpSheetState = MutableStateFlow<YtDlpSheetState>(YtDlpSheetState.Idle)
    val ytDlpSheetState: StateFlow<YtDlpSheetState> = _ytDlpSheetState.asStateFlow()

    private val _ytDlpUpdateState = MutableStateFlow<YtDlpUpdateState>(YtDlpUpdateState.Idle)
    val ytDlpUpdateState: StateFlow<YtDlpUpdateState> = _ytDlpUpdateState.asStateFlow()

    private val _ytDlpVersion = MutableStateFlow("")
    val ytDlpVersion: StateFlow<String> = _ytDlpVersion.asStateFlow()

    val downloads: StateFlow<List<DownloadEntity>> = dao.observeAll()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    fun startDownload(media: CapturedMedia) {
        viewModelScope.launch(Dispatchers.IO) {
            val safeName = DownloadFormatting.sanitizeFileName(media.displayName, media.contentType)
            val entity = DownloadEntity(
                fileName = safeName,
                url = media.url,
                mimeType = media.contentType.ifBlank { "video/mp4" },
                cookie = media.cookie,
                userAgent = media.userAgent,
                referer = media.referer,
                totalBytes = media.contentLength,
                status = DownloadStatus.QUEUED.name,
                downloadType = DownloadEntity.TYPE_DIRECT
            )
            val id = dao.insert(entity)
            DownloadForegroundService.start(getApplication(), id)
        }
    }

    fun prefetchUrlInBackground(url: String) {
        YtDlpManager.prefetchInBackground(getApplication(), url)
    }

    fun cancelBackgroundPrefetch() {
        YtDlpManager.cancelBackgroundPrefetch()
    }

    /**
     * Opens the analyzed quality list instantly (0ms) if pre-fetch is already cached in RAM;
     * otherwise opens the 0-ms QuickPicker AND joins/starts background analysis so the sheet
     * automatically upgrades to exact qualities & MB sizes as soon as it completes!
     */
    fun openYtDlpQuickPicker(url: String) {
        ytDlpInspectJob?.cancel()

        val cached = YtDlpManager.getCachedResult(url)
        if (cached != null) {
            _ytDlpSheetState.value = YtDlpSheetState.Ready(cached)
            return
        }

        _ytDlpSheetState.value = YtDlpSheetState.QuickPicker(url = url, isAnalyzingInBackground = true)
        ytDlpInspectJob = viewModelScope.launch {
            try {
                val result = YtDlpManager.fetchVideoInfo(getApplication(), url)
                val current = _ytDlpSheetState.value
                if (current is YtDlpSheetState.QuickPicker &&
                    YtDlpManager.normalizeUrlKey(current.url) == YtDlpManager.normalizeUrlKey(url)
                ) {
                    _ytDlpSheetState.value = YtDlpSheetState.Ready(result)
                }
            } catch (_: Exception) {
                val current = _ytDlpSheetState.value
                if (current is YtDlpSheetState.QuickPicker &&
                    YtDlpManager.normalizeUrlKey(current.url) == YtDlpManager.normalizeUrlKey(url)
                ) {
                    _ytDlpSheetState.value = current.copy(isAnalyzingInBackground = false)
                }
            }
        }
    }

    fun inspectYtDlpUrl(url: String) {
        ytDlpInspectJob?.cancel()
        val cached = YtDlpManager.getCachedResult(url)
        if (cached != null) {
            _ytDlpSheetState.value = YtDlpSheetState.Ready(cached)
            return
        }
        _ytDlpSheetState.value = YtDlpSheetState.Loading(url)
        ytDlpInspectJob = viewModelScope.launch {
            try {
                val result = YtDlpManager.fetchVideoInfo(getApplication(), url)
                _ytDlpSheetState.value = YtDlpSheetState.Ready(result)
            } catch (e: YtDlpAuthRequiredException) {
                _ytDlpSheetState.value = YtDlpSheetState.Error(
                    url = url,
                    message = e.message,
                    authPlatform = e.platform ?: SocialPlatform.fromUrl(url)
                )
            } catch (e: Exception) {
                val s = LanguageManager.strings(getApplication())
                val isAuth = YtDlpManager.isAuthRequiredError(e.message)
                _ytDlpSheetState.value = YtDlpSheetState.Error(
                    url = url,
                    message = if (isAuth) s.authRequiredError else (e.message ?: s.resolveFailedTitle),
                    authPlatform = if (isAuth) SocialPlatform.fromUrl(url) else null
                )
            }
        }
    }

    fun startYtDlpDownload(
        result: YtDlpVideoResult,
        option: YtDlpFormatOption,
        onStarted: (String) -> Unit
    ) {
        _ytDlpSheetState.value = YtDlpSheetState.Idle
        viewModelScope.launch(Dispatchers.IO) {
            val cleanTitle = result.title
                .replace(Regex("[^\\p{L}\\p{N}._\\- ]"), "_")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(70)
                .ifBlank { "video_${System.currentTimeMillis()}" }

            val suffix = if (option.isAudioOnly) {
                ""
            } else {
                val q = option.label.substringBefore(' ').replace(Regex("[^a-zA-Z0-9]"), "")
                if (q.isNotBlank() && q.endsWith("p")) "_$q" else ""
            }
            val fileName = "${cleanTitle}${suffix}.${option.extension}"
            val mime = when (option.extension) {
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                else -> "video/mp4"
            }

            // Fast-path routing:
            // 1) Adaptive MP4 video + M4A audio (e.g. YouTube 1080p/720p via NewPipe) -> 8-thread OkHttp + native MediaMuxer!
            // 2) Single direct HTTP stream (muxed MP4 or M4A audio) -> 4-8 thread OkHttp directly!
            // 3) MP3 extraction or WebM/VP9-only 2K/4K -> yt-dlp + FFmpeg (--load-info-json cached)!
            val s = LanguageManager.strings(getApplication())
            val entity = when {
                !option.isAudioOnly && option.directUrl.isNotBlank() && option.directAudioUrl.isNotBlank() -> {
                    DownloadEntity(
                        fileName = fileName,
                        url = option.directUrl,
                        audioUrl = option.directAudioUrl,
                        mimeType = "video/mp4",
                        cookie = option.directCookie,
                        userAgent = option.directUserAgent,
                        referer = option.directReferer,
                        totalBytes = option.estimatedBytes,
                        threadCount = 8,
                        supportsRange = true,
                        status = DownloadStatus.QUEUED.name,
                        downloadType = DownloadEntity.TYPE_ADAPTIVE_MUX,
                        phaseLabel = s.phaseDownloadingVideo
                    )
                }
                option.directUrl.isNotBlank() && option.directAudioUrl.isBlank() && option.audioFormat != "mp3" -> {
                    DownloadEntity(
                        fileName = fileName,
                        url = option.directUrl,
                        mimeType = mime,
                        cookie = option.directCookie,
                        userAgent = option.directUserAgent,
                        referer = option.directReferer,
                        totalBytes = option.estimatedBytes,
                        status = DownloadStatus.QUEUED.name,
                        downloadType = DownloadEntity.TYPE_DIRECT
                    )
                }
                else -> {
                    DownloadEntity(
                        fileName = fileName,
                        url = result.sourceUrl,
                        mimeType = mime,
                        cookie = "",
                        userAgent = "",
                        referer = "",
                        totalBytes = option.estimatedBytes,
                        threadCount = 1,
                        status = DownloadStatus.QUEUED.name,
                        downloadType = DownloadEntity.TYPE_YTDLP,
                        ytdlpFormat = option.formatSelector,
                        ytdlpAudioFormat = option.audioFormat,
                        phaseLabel = s.preparing
                    )
                }
            }
            val id = dao.insert(entity)
            DownloadForegroundService.start(getApplication(), id)
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                onStarted(fileName)
            }
        }
    }

    fun quickStartYtDlpPreset(
        url: String,
        maxHeight: Int?,
        audioFormat: String,
        onStarted: (String) -> Unit
    ) {
        ytDlpInspectJob?.cancel()
        _ytDlpSheetState.value = YtDlpSheetState.Idle
        viewModelScope.launch(Dispatchers.IO) {
            val isAudioOnly = audioFormat.isNotBlank()
            val platform = com.idm.mobile.download.ytdlp.SupportedPlatformMatcher.platformDisplayName(url)
            val stamp = System.currentTimeMillis().toString().takeLast(5)
            val ext = if (isAudioOnly) audioFormat else "mp4"
            val qualityTag = when {
                isAudioOnly -> audioFormat.uppercase()
                maxHeight != null && maxHeight > 0 -> "${maxHeight}p"
                else -> "EnIyi"
            }
            val fileName = "${platform}_${qualityTag}_${stamp}.$ext"
            val mime = when (ext) {
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                else -> "video/mp4"
            }
            val selector = if (isAudioOnly) {
                if (audioFormat == "m4a") "bestaudio[ext=m4a]/bestaudio/best" else "bestaudio/best"
            } else {
                YtDlpManager.buildVideoFormatSelector(maxHeight)
            }
            val s = LanguageManager.strings(getApplication())
            val entity = DownloadEntity(
                fileName = fileName,
                url = url,
                mimeType = mime,
                cookie = "",
                userAgent = "",
                referer = "",
                totalBytes = -1L,
                threadCount = 1,
                status = DownloadStatus.QUEUED.name,
                downloadType = DownloadEntity.TYPE_YTDLP,
                ytdlpFormat = selector,
                ytdlpAudioFormat = audioFormat,
                phaseLabel = s.phaseFindingVideo
            )
            val id = dao.insert(entity)
            DownloadForegroundService.start(getApplication(), id)
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                onStarted(fileName)
            }
        }
    }

    fun dismissYtDlpSheet() {
        ytDlpInspectJob?.cancel()
        _ytDlpSheetState.value = YtDlpSheetState.Idle
    }

    fun refreshYtDlpVersion() {
        viewModelScope.launch {
            _ytDlpVersion.value = YtDlpManager.getVersion(getApplication())
        }
    }

    fun updateYtDlpEngine() {
        if (_ytDlpUpdateState.value is YtDlpUpdateState.Updating) return
        _ytDlpUpdateState.value = YtDlpUpdateState.Updating
        viewModelScope.launch {
            val (ok, msg) = YtDlpManager.updateEngine(getApplication())
            _ytDlpVersion.value = YtDlpManager.getVersion(getApplication())
            _ytDlpUpdateState.value = YtDlpUpdateState.Finished(ok, msg)
        }
    }

    fun clearYtDlpUpdateState() {
        _ytDlpUpdateState.value = YtDlpUpdateState.Idle
    }

    fun inspectHlsMedia(
        media: CapturedMedia,
        onDirectHlsStarted: (String) -> Unit
    ) {
        inspectJob?.cancel()

        if (media.hlsVariants.isNotEmpty()) {
            if (media.hlsVariants.size > 1) {
                _hlsInspectionState.value = HlsInspectionState.MasterSelection(
                    media = media,
                    variants = media.hlsVariants
                )
            } else {
                val only = media.hlsVariants.first()
                _hlsInspectionState.value = HlsInspectionState.Idle
                viewModelScope.launch {
                    val fileName = startHlsDownloadInternal(
                        media = media,
                        playlistUrl = only.url,
                        audioUrl = only.audioUrl,
                        qualityLabel = only.qualityLabel
                    )
                    onDirectHlsStarted(fileName)
                }
            }
            return
        }

        _hlsInspectionState.value = HlsInspectionState.Loading(media)

        inspectJob = viewModelScope.launch {
            try {
                val parsed = hlsParser.fetchAndParse(
                    url = media.url,
                    cookie = media.cookie,
                    userAgent = media.userAgent,
                    referer = media.referer
                )
                when (parsed) {
                    is HlsPlaylist.MasterPlaylist -> {
                        val sampleDuration = parsed.variants.firstOrNull()?.let { sample ->
                            runCatching {
                                when (val sub = hlsParser.fetchAndParse(
                                    url = sample.url,
                                    cookie = media.cookie,
                                    userAgent = media.userAgent,
                                    referer = media.referer
                                )) {
                                    is HlsPlaylist.MediaPlaylist -> sub.totalDurationSec
                                    is HlsPlaylist.MasterPlaylist -> 0.0
                                }
                            }.getOrDefault(0.0)
                        } ?: 0.0

                        val enriched = if (sampleDuration >= 1.0) {
                            parsed.variants.map { v ->
                                val est = if (v.bandwidth > 0L) ((v.bandwidth / 8.0) * sampleDuration).toLong() else -1L
                                v.copy(estimatedTotalBytes = est)
                            }
                        } else {
                            parsed.variants
                        }

                        if (enriched.size == 1) {
                            val only = enriched.first()
                            _hlsInspectionState.value = HlsInspectionState.Idle
                            val fileName = startHlsDownloadInternal(
                                media = media,
                                playlistUrl = only.url,
                                audioUrl = only.audioUrl,
                                qualityLabel = only.qualityLabel
                            )
                            onDirectHlsStarted(fileName)
                        } else {
                            _hlsInspectionState.value = HlsInspectionState.MasterSelection(
                                media = media,
                                variants = enriched
                            )
                        }
                    }

                    is HlsPlaylist.MediaPlaylist -> {
                        _hlsInspectionState.value = HlsInspectionState.Idle
                        val fileName = startHlsDownloadInternal(
                            media = media,
                            playlistUrl = parsed.baseUrl,
                            audioUrl = null,
                            qualityLabel = null
                        )
                        onDirectHlsStarted(fileName)
                    }
                }
            } catch (e: Exception) {
                _hlsInspectionState.value = HlsInspectionState.Error(
                    e.message ?: LanguageManager.strings(getApplication()).hlsErrorTitle
                )
            }
        }
    }

    fun selectHlsVariant(
        media: CapturedMedia,
        variant: HlsVariant,
        onStarted: (String) -> Unit
    ) {
        _hlsInspectionState.value = HlsInspectionState.Idle
        viewModelScope.launch {
            val fileName = startHlsDownloadInternal(
                media = media,
                playlistUrl = variant.url,
                audioUrl = variant.audioUrl,
                qualityLabel = variant.qualityLabel
            )
            onStarted(fileName)
        }
    }

    fun dismissHlsInspection() {
        inspectJob?.cancel()
        _hlsInspectionState.value = HlsInspectionState.Idle
    }

    private suspend fun startHlsDownloadInternal(
        media: CapturedMedia,
        playlistUrl: String,
        audioUrl: String?,
        qualityLabel: String?
    ): String {
        val rawBase = media.displayName
            .substringBeforeLast('.', media.displayName)
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            .trim()
            .ifBlank { "hls_video_${System.currentTimeMillis()}" }

        val suffix = qualityLabel
            ?.replace(Regex("[^a-zA-Z0-9]"), "")
            ?.takeIf { it.isNotBlank() }
            ?.let { "_$it" }
            .orEmpty()

        val finalFileName = "${rawBase}${suffix}.mp4"
        val entity = DownloadEntity(
            fileName = finalFileName,
            url = playlistUrl,
            mimeType = "video/mp4",
            cookie = media.cookie,
            userAgent = media.userAgent,
            referer = media.referer,
            totalBytes = -1L,
            threadCount = 8,
            status = DownloadStatus.QUEUED.name,
            downloadType = DownloadEntity.TYPE_HLS,
            audioUrl = audioUrl.orEmpty(),
            phaseLabel = LanguageManager.strings(getApplication()).statusQueued
        )
        val id = dao.insert(entity)
        DownloadForegroundService.start(getApplication(), id)
        return finalFileName
    }

    fun pauseDownload(id: Long) {
        DownloadForegroundService.pause(getApplication(), id)
    }

    fun resumeDownload(id: Long) {
        DownloadForegroundService.resume(getApplication(), id)
    }

    fun cancelDownload(id: Long) {
        DownloadForegroundService.cancel(getApplication(), id)
    }

    fun deleteDownload(entity: DownloadEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            if (entity.downloadStatus == DownloadStatus.DOWNLOADING ||
                entity.downloadStatus == DownloadStatus.QUEUED
            ) {
                DownloadForegroundService.cancel(getApplication(), entity.id)
            }
            if (entity.tempFilePath.isNotBlank()) {
                val temp = File(entity.tempFilePath)
                if (temp.isDirectory) temp.deleteRecursively() else temp.delete()
            }
            dao.deleteById(entity.id)
        }
    }
}

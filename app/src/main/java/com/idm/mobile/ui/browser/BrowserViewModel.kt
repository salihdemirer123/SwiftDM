package com.idm.mobile.ui.browser

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.idm.mobile.IdmApplication
import com.idm.mobile.download.MultiThreadDownloadEngine
import com.idm.mobile.download.hls.HlsPlaylist
import com.idm.mobile.download.hls.HlsPlaylistParser
import com.idm.mobile.media.CapturedMedia
import com.idm.mobile.media.MediaSnifferBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class BrowserUiState(
    val currentUrl: String = UrlFormatter.DEFAULT_HOME_URL,
    val pageTitle: String = "",
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val isInitialPageReady: Boolean = false,
    val capturedMedia: List<CapturedMedia> = emptyList()
)

class BrowserViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    val geckoSession: GeckoSession

    private val hlsParser = HlsPlaylistParser(MultiThreadDownloadEngine.defaultClient())
    private val knownHlsChildUrls = ConcurrentHashMap.newKeySet<String>()
    private val pageGeneration = AtomicInteger(0)

    private var lastCommittedBaseUrl: String = UrlFormatter.DEFAULT_HOME_URL
    private var startedRealInitialPage: Boolean = false

    init {
        val runtime = (application as IdmApplication).geckoRuntime
        val sessionSettings = GeckoSessionSettings.Builder()
            .usePrivateMode(false)
            .build()

        geckoSession = GeckoSession(sessionSettings).apply {
            navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onLocationChange(
                    session: GeckoSession,
                    url: String?,
                    perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                    hasUserGesture: Boolean
                ) {
                    if (!url.isNullOrBlank()) {
                        val newBaseUrl = url.substringBefore('#')
                        val pageChanged = newBaseUrl != lastCommittedBaseUrl
                        if (pageChanged) {
                            lastCommittedBaseUrl = newBaseUrl
                            pageGeneration.incrementAndGet()
                            knownHlsChildUrls.clear()
                        }
                        _uiState.update { state ->
                            state.copy(
                                currentUrl = url,
                                capturedMedia = if (pageChanged) emptyList() else state.capturedMedia
                            )
                        }
                    }
                }

                override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                    _uiState.update { it.copy(canGoBack = canGoBack) }
                }

                override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                    _uiState.update { it.copy(canGoForward = canGoForward) }
                }
            }

            progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onPageStart(session: GeckoSession, url: String) {
                    if (url.startsWith("http://", ignoreCase = true) ||
                        url.startsWith("https://", ignoreCase = true)
                    ) {
                        startedRealInitialPage = true
                    }
                    _uiState.update {
                        it.copy(
                            currentUrl = url,
                            isLoading = true,
                            progress = 10
                        )
                    }
                }

                override fun onPageStop(session: GeckoSession, success: Boolean) {
                    val markReady = startedRealInitialPage
                    if (markReady && !_uiState.value.isInitialPageReady) {
                        Log.i("BrowserViewModel", "Initial page ready (onPageStop, success=$success)")
                    }
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            progress = 100,
                            isInitialPageReady = it.isInitialPageReady || markReady
                        )
                    }
                }

                override fun onProgressChange(session: GeckoSession, progress: Int) {
                    _uiState.update {
                        it.copy(
                            progress = progress,
                            isLoading = progress in 1..99
                        )
                    }
                }
            }

            contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onTitleChange(session: GeckoSession, title: String?) {
                    _uiState.update { it.copy(pageTitle = title.orEmpty()) }
                }

                override fun onFirstContentfulPaint(session: GeckoSession) {
                    if (startedRealInitialPage && !_uiState.value.isInitialPageReady) {
                        Log.i("BrowserViewModel", "Initial page ready (onFirstContentfulPaint)")
                        _uiState.update { it.copy(isInitialPageReady = true) }
                    }
                }
            }

            open(runtime)
            loadUri(UrlFormatter.DEFAULT_HOME_URL)
        }

        // Collect media streams detected by the built-in WebExtension
        viewModelScope.launch {
            MediaSnifferBridge.detectedMedia.collect { media ->
                val key = media.normalizedKey
                // Drop child HLS variant playlists that already belong to a captured Master Playlist
                if (media.isHlsStream && knownHlsChildUrls.contains(key)) {
                    return@collect
                }

                var wasAdded = false
                _uiState.update { state ->
                    if (state.capturedMedia.any { it.normalizedKey == key }) {
                        state
                    } else {
                        wasAdded = true
                        state.copy(capturedMedia = listOf(media) + state.capturedMedia)
                    }
                }

                if (wasAdded && media.isHlsStream) {
                    val currentGen = pageGeneration.get()
                    inspectAndGroupHlsInBackground(media, currentGen)
                }
            }
        }
    }

    private fun inspectAndGroupHlsInBackground(media: CapturedMedia, generation: Int) {
        viewModelScope.launch {
            val parsed = runCatching {
                hlsParser.fetchAndParse(
                    url = media.url,
                    cookie = media.cookie,
                    userAgent = media.userAgent,
                    referer = media.referer
                )
            }.getOrNull() ?: return@launch

            if (pageGeneration.get() != generation) return@launch

            when (parsed) {
                is HlsPlaylist.MasterPlaylist -> {
                    val masterKey = media.normalizedKey
                    val childKeys = buildSet {
                        for (variant in parsed.variants) {
                            val vKey = variant.url.substringBefore('#')
                            if (vKey != masterKey) add(vKey)
                            variant.audioUrl?.substringBefore('#')?.let { aKey ->
                                if (aKey != masterKey) add(aKey)
                            }
                        }
                    }
                    knownHlsChildUrls.addAll(childKeys)

                    // Fetch ONE child variant playlist (~1-3 KB) to get total duration for ~MB size estimates
                    val sampleDurationSec = parsed.variants.firstOrNull()?.let { sampleVariant ->
                        runCatching {
                            when (val sub = hlsParser.fetchAndParse(
                                url = sampleVariant.url,
                                cookie = media.cookie,
                                userAgent = media.userAgent,
                                referer = media.referer
                            )) {
                                is HlsPlaylist.MediaPlaylist -> sub.totalDurationSec
                                is HlsPlaylist.MasterPlaylist -> 0.0
                            }
                        }.getOrDefault(0.0)
                    } ?: 0.0

                    val enrichedVariants = if (sampleDurationSec >= 1.0) {
                        parsed.variants.map { v ->
                            val estBytes = if (v.bandwidth > 0L) {
                                ((v.bandwidth / 8.0) * sampleDurationSec).toLong()
                            } else {
                                -1L
                            }
                            v.copy(estimatedTotalBytes = estBytes)
                        }
                    } else {
                        parsed.variants
                    }

                    if (pageGeneration.get() != generation) return@launch

                    _uiState.update { state ->
                        val updated = state.capturedMedia
                            .filterNot { it.normalizedKey in childKeys }
                            .map { item ->
                                if (item.normalizedKey == masterKey) {
                                    item.copy(
                                        hlsVariants = enrichedVariants,
                                        hlsDurationSec = sampleDurationSec
                                    )
                                } else {
                                    item
                                }
                            }
                        state.copy(capturedMedia = updated)
                    }
                }

                is HlsPlaylist.MediaPlaylist -> {
                    val mediaKey = media.normalizedKey
                    _uiState.update { state ->
                        if (knownHlsChildUrls.contains(mediaKey)) {
                            state.copy(
                                capturedMedia = state.capturedMedia.filterNot { it.normalizedKey == mediaKey }
                            )
                        } else {
                            state.copy(
                                capturedMedia = state.capturedMedia.map { item ->
                                    if (item.normalizedKey == mediaKey) {
                                        item.copy(
                                            hlsDurationSec = parsed.totalDurationSec,
                                            hlsSegmentCount = parsed.segments.size
                                        )
                                    } else {
                                        item
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    fun loadInput(input: String) {
        val targetUrl = UrlFormatter.formatInput(input)
        _uiState.update { it.copy(currentUrl = targetUrl) }
        geckoSession.loadUri(targetUrl)
    }

    fun goHome() {
        loadInput(UrlFormatter.DEFAULT_HOME_URL)
    }

    fun goBack() {
        if (_uiState.value.canGoBack) {
            geckoSession.goBack()
        }
    }

    fun goForward() {
        if (_uiState.value.canGoForward) {
            geckoSession.goForward()
        }
    }

    fun reloadOrStop() {
        if (_uiState.value.isLoading) {
            geckoSession.stop()
        } else {
            geckoSession.reload()
        }
    }

    fun clearCapturedMedia() {
        pageGeneration.incrementAndGet()
        knownHlsChildUrls.clear()
        _uiState.update { it.copy(capturedMedia = emptyList()) }
    }

    fun setSessionActive(active: Boolean) {
        geckoSession.setActive(active)
    }

    override fun onCleared() {
        geckoSession.close()
        super.onCleared()
    }
}

package com.idm.mobile

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.idm.mobile.download.ytdlp.YtDlpManager
import com.idm.mobile.ui.browser.BrowserScreen
import com.idm.mobile.ui.browser.BrowserViewModel
import com.idm.mobile.ui.i18n.LanguageManager
import com.idm.mobile.ui.splash.SplashScreen
import com.idm.mobile.ui.theme.IdmMobileTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val pendingOpenUrl = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        LanguageManager.init(applicationContext)

        // Initialize YoutubeDL + FFmpeg and check for updates at most once every 24h in background
        YtDlpManager.prewarmAndAutoUpdateAsync(applicationContext)

        intent?.getStringExtra(EXTRA_OPEN_URL)?.takeIf { it.isNotBlank() }?.let {
            pendingOpenUrl.value = it
        }

        setContent {
            IdmMobileTheme {
                val browserViewModel: BrowserViewModel = viewModel()
                val browserUiState by browserViewModel.uiState.collectAsState()
                val externalOpenUrl by pendingOpenUrl.collectAsState()
                var showSplash by rememberSaveable { mutableStateOf(true) }

                LaunchedEffect(externalOpenUrl) {
                    val target = externalOpenUrl
                    if (!target.isNullOrBlank()) {
                        browserViewModel.loadInput(target)
                        pendingOpenUrl.value = null
                    }
                }

                LaunchedEffect(showSplash) {
                    if (!showSplash) {
                        enableEdgeToEdge()
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    // Mount BrowserScreen with VISIBLE GeckoView immediately so Google loads & paints
                    // underneath the opaque splash screen before splash fades out.
                    BrowserScreen(
                        isSplashVisible = showSplash,
                        viewModel = browserViewModel
                    )

                    AnimatedVisibility(
                        visible = showSplash,
                        enter = EnterTransition.None,
                        exit = fadeOut(animationSpec = tween(durationMillis = 420))
                    ) {
                        SplashScreen(
                            isPageReady = browserUiState.isInitialPageReady,
                            onFinished = { showSplash = false }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_OPEN_URL)?.takeIf { it.isNotBlank() }?.let {
            pendingOpenUrl.value = it
        }
    }

    companion object {
        const val EXTRA_OPEN_URL = "extra_open_url"
    }
}

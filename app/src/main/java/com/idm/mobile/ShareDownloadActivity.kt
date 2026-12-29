package com.idm.mobile

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.idm.mobile.download.ytdlp.SupportedPlatformMatcher
import com.idm.mobile.download.ytdlp.YtDlpFormatOption
import com.idm.mobile.download.ytdlp.YtDlpManager
import com.idm.mobile.download.ytdlp.YtDlpVideoResult
import com.idm.mobile.ui.browser.YtDlpFormatBottomSheet
import com.idm.mobile.ui.downloads.DownloadViewModel
import com.idm.mobile.ui.i18n.LanguageManager
import com.idm.mobile.ui.i18n.LocalAppStrings
import com.idm.mobile.ui.theme.IdmMobileTheme
import kotlinx.coroutines.flow.MutableStateFlow

class ShareDownloadActivity : ComponentActivity() {

    private val sharedUrlFlow = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        LanguageManager.init(applicationContext)
        YtDlpManager.prewarmAsync(applicationContext)

        val initialUrl = extractUrlFromIntent(intent)
        if (initialUrl.isNullOrBlank()) {
            Toast.makeText(this, LanguageManager.strings(this).noValidVideoLink, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        sharedUrlFlow.value = initialUrl

        setContent {
            val downloadViewModel: DownloadViewModel = viewModel()
            val ytDlpSheetState by downloadViewModel.ytDlpSheetState.collectAsState()
            val incomingUrl by sharedUrlFlow.collectAsState()
            val context = LocalContext.current

            var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }

            val permissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) { _ ->
                pendingAction?.invoke()
                pendingAction = null
            }

            fun runWithNotificationPermission(action: () -> Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    pendingAction = action
                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    action()
                }
            }

            LaunchedEffect(incomingUrl) {
                val target = incomingUrl
                if (!target.isNullOrBlank()) {
                    downloadViewModel.openYtDlpQuickPicker(target)
                }
            }

            IdmMobileTheme {
                val strings = LocalAppStrings.current
                YtDlpFormatBottomSheet(
                    state = ytDlpSheetState,
                    onDismiss = {
                        downloadViewModel.dismissYtDlpSheet()
                        finish()
                    },
                    onAnalyzeFull = { url ->
                        downloadViewModel.inspectYtDlpUrl(url)
                    },
                    onQuickPreset = { url, maxHeight, audioFormat ->
                        runWithNotificationPermission {
                            downloadViewModel.quickStartYtDlpPreset(url, maxHeight, audioFormat) { _ ->
                                Toast.makeText(
                                    context,
                                    strings.backgroundDownloadStarted,
                                    Toast.LENGTH_SHORT
                                ).show()
                                finish()
                            }
                        }
                    },
                    onSelectOption = { result: YtDlpVideoResult, option: YtDlpFormatOption ->
                        runWithNotificationPermission {
                            downloadViewModel.startYtDlpDownload(result, option) { startedName ->
                                Toast.makeText(
                                    context,
                                    strings.downloadStarted(startedName),
                                    Toast.LENGTH_SHORT
                                ).show()
                                finish()
                            }
                        }
                    },
                    onOpenAuthLogin = { platform ->
                        downloadViewModel.dismissYtDlpSheet()
                        val openBrowser = Intent(this@ShareDownloadActivity, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                            if (platform != null) {
                                putExtra(MainActivity.EXTRA_OPEN_URL, platform.loginUrl)
                            }
                        }
                        startActivity(openBrowser)
                        finish()
                    },
                    onOpenInBrowser = { targetUrl ->
                        downloadViewModel.dismissYtDlpSheet()
                        val openBrowser = Intent(this@ShareDownloadActivity, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                            putExtra(MainActivity.EXTRA_OPEN_URL, targetUrl)
                        }
                        startActivity(openBrowser)
                        finish()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val url = extractUrlFromIntent(intent)
        if (!url.isNullOrBlank()) {
            sharedUrlFlow.value = url
        }
    }

    private fun extractUrlFromIntent(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND) return null
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        return SupportedPlatformMatcher.extractFirstUrl(text)
    }
}

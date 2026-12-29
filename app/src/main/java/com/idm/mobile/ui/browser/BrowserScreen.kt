package com.idm.mobile.ui.browser

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.idm.mobile.cookies.CookieBridgeManager
import com.idm.mobile.cookies.SocialPlatform
import com.idm.mobile.download.DownloadStatus
import com.idm.mobile.download.ytdlp.SupportedPlatformMatcher
import com.idm.mobile.media.CapturedMedia
import com.idm.mobile.ui.downloads.DownloadViewModel
import com.idm.mobile.ui.downloads.DownloadsScreen
import com.idm.mobile.ui.i18n.LanguageManager
import com.idm.mobile.ui.i18n.LocalAppStrings
import org.mozilla.geckoview.GeckoView

@Composable
fun BrowserScreen(
    isSplashVisible: Boolean = false,
    viewModel: BrowserViewModel = viewModel(),
    downloadViewModel: DownloadViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val downloads by downloadViewModel.downloads.collectAsState()
    val hlsInspectionState by downloadViewModel.hlsInspectionState.collectAsState()
    val ytDlpSheetState by downloadViewModel.ytDlpSheetState.collectAsState()
    val needsFirstLaunchLanguage by LanguageManager.needsFirstLaunchChoice.collectAsState()
    val strings = LocalAppStrings.current

    val lifecycleOwner = LocalLifecycleOwner.current
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current

    val addressState = rememberTextFieldState(initialText = uiState.currentUrl)
    var isAddressBarFocused by remember { mutableStateOf(false) }
    var showMediaSheet by remember { mutableStateOf(false) }
    var showDownloadsScreen by remember { mutableStateOf(false) }
    var pendingDownloadMedia by remember { mutableStateOf<CapturedMedia?>(null) }
    var pendingYtDlpAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var browserContainerSize by remember { mutableStateOf(IntSize.Zero) }

    val isSupportedPlatform = SupportedPlatformMatcher.isDownloadableVideoPageUrl(uiState.currentUrl)

    LaunchedEffect(uiState.currentUrl, isSupportedPlatform) {
        if (isSupportedPlatform) {
            downloadViewModel.prefetchUrlInBackground(uiState.currentUrl)
        } else {
            downloadViewModel.cancelBackgroundPrefetch()
        }
    }

    val activeDownloadCount = downloads.count {
        it.downloadStatus == DownloadStatus.DOWNLOADING || it.downloadStatus == DownloadStatus.QUEUED
    }

    fun dispatchMediaDownload(media: CapturedMedia) {
        if (media.isHlsStream) {
            downloadViewModel.inspectHlsMedia(media) { startedName ->
                Toast.makeText(context, strings.hlsDownloadStarted(startedName), Toast.LENGTH_SHORT).show()
            }
        } else {
            downloadViewModel.startDownload(media)
            Toast.makeText(context, strings.downloadStarted(media.displayName), Toast.LENGTH_SHORT).show()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        pendingDownloadMedia?.let { media ->
            dispatchMediaDownload(media)
            pendingDownloadMedia = null
        }
        pendingYtDlpAction?.invoke()
        pendingYtDlpAction = null
    }

    fun triggerDownload(media: CapturedMedia) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownloadMedia = media
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            dispatchMediaDownload(media)
        }
    }

    fun runWithNotificationPermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingYtDlpAction = action
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            action()
        }
    }

    LaunchedEffect(uiState.capturedMedia.isEmpty(), isSupportedPlatform) {
        if (uiState.capturedMedia.isEmpty() && !isSupportedPlatform) {
            showMediaSheet = false
        }
    }

    LaunchedEffect(uiState.currentUrl, isAddressBarFocused) {
        if (!isAddressBarFocused && addressState.text.toString() != uiState.currentUrl) {
            addressState.setTextAndPlaceCursorAtEnd(uiState.currentUrl)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.setSessionActive(true)
                Lifecycle.Event.ON_STOP -> viewModel.setSessionActive(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    BackHandler(enabled = !showDownloadsScreen && uiState.canGoBack) {
        viewModel.goBack()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                BrowserTopBar(
                    addressState = addressState,
                    isFocused = isAddressBarFocused,
                    onFocusChanged = { isAddressBarFocused = it },
                    canGoBack = uiState.canGoBack,
                    canGoForward = uiState.canGoForward,
                    isLoading = uiState.isLoading,
                    hasActiveDownloads = activeDownloadCount > 0,
                    onHomeClick = {
                        focusManager.clearFocus()
                        viewModel.goHome()
                    },
                    onBackClick = {
                        focusManager.clearFocus()
                        viewModel.goBack()
                    },
                    onForwardClick = {
                        focusManager.clearFocus()
                        viewModel.goForward()
                    },
                    onReloadOrStopClick = {
                        focusManager.clearFocus()
                        viewModel.reloadOrStop()
                    },
                    onDownloadsClick = {
                        focusManager.clearFocus()
                        showDownloadsScreen = true
                    },
                    onSubmit = {
                        focusManager.clearFocus()
                        viewModel.loadInput(addressState.text.toString())
                    }
                )

                if (uiState.isLoading) {
                    LinearProgressIndicator(
                        progress = { (uiState.progress.coerceIn(0, 100)) / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                    )
                } else {
                    HorizontalDivider(thickness = 0.5.dp)
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .onSizeChanged { browserContainerSize = it }
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            GeckoView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                coverUntilFirstPaint(0xFF0D0F12.toInt())
                                setSession(viewModel.geckoSession)
                            }
                        },
                        update = { geckoView ->
                            if (geckoView.session !== viewModel.geckoSession) {
                                geckoView.setSession(viewModel.geckoSession)
                            }
                            // Keep GeckoView VISIBLE during splash so Gecko creates its Surface
                            // and paints Google underneath the opaque splash overlay!
                            geckoView.visibility = if (showDownloadsScreen) View.INVISIBLE else View.VISIBLE
                        },
                        onRelease = { geckoView ->
                            geckoView.releaseSession()
                        }
                    )

                    DraggableIdmDownloadButton(
                        count = uiState.capturedMedia.size,
                        showPlatformBadge = isSupportedPlatform,
                        containerSize = browserContainerSize,
                        onClick = {
                            if (uiState.capturedMedia.isEmpty() && isSupportedPlatform) {
                                downloadViewModel.openYtDlpQuickPicker(uiState.currentUrl)
                            } else {
                                showMediaSheet = true
                            }
                        }
                    )
                }
            }
        }

        if (showMediaSheet && (uiState.capturedMedia.isNotEmpty() || isSupportedPlatform)) {
            CapturedMediaBottomSheet(
                mediaList = uiState.capturedMedia,
                currentPageUrl = uiState.currentUrl,
                isSupportedPlatform = isSupportedPlatform,
                onDismiss = { showMediaSheet = false },
                onClearAll = {
                    viewModel.clearCapturedMedia()
                    if (!isSupportedPlatform) showMediaSheet = false
                },
                onDownloadClick = { media ->
                    showMediaSheet = false
                    triggerDownload(media)
                },
                onYtDlpAnalyzeClick = { url ->
                    showMediaSheet = false
                    downloadViewModel.openYtDlpQuickPicker(url)
                }
            )
        }

        HlsInspectionDialog(
            state = hlsInspectionState,
            onDismiss = { downloadViewModel.dismissHlsInspection() },
            onSelectVariant = { media, variant ->
                downloadViewModel.selectHlsVariant(media, variant) { startedName ->
                    Toast.makeText(context, strings.hlsDownloadStarted(startedName), Toast.LENGTH_SHORT).show()
                }
            }
        )

        YtDlpFormatBottomSheet(
            state = ytDlpSheetState,
            onDismiss = { downloadViewModel.dismissYtDlpSheet() },
            onAnalyzeFull = { url -> downloadViewModel.inspectYtDlpUrl(url) },
            onQuickPreset = { url, maxHeight, audioFormat ->
                runWithNotificationPermission {
                    downloadViewModel.quickStartYtDlpPreset(url, maxHeight, audioFormat) { _ ->
                        Toast.makeText(context, strings.backgroundDownloadStarted, Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onSelectOption = { result, option ->
                runWithNotificationPermission {
                    downloadViewModel.startYtDlpDownload(result, option) { startedName ->
                        Toast.makeText(context, strings.downloadStarted(startedName), Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onOpenAuthLogin = { platform ->
                downloadViewModel.dismissYtDlpSheet()
                if (platform != null) {
                    showDownloadsScreen = false
                    viewModel.loadInput(platform.loginUrl)
                } else {
                    showDownloadsScreen = true
                }
            },
            onOpenInBrowser = { targetUrl ->
                downloadViewModel.dismissYtDlpSheet()
                showDownloadsScreen = false
                viewModel.loadInput(targetUrl)
            }
        )

        if (showDownloadsScreen) {
            DownloadsScreen(
                downloads = downloads,
                onBack = { showDownloadsScreen = false },
                onOpenPlatformLogin = { platform ->
                    showDownloadsScreen = false
                    viewModel.loadInput(platform.loginUrl)
                },
                onOpenUrlInBrowser = { targetUrl ->
                    showDownloadsScreen = false
                    viewModel.loadInput(targetUrl)
                },
                onPause = { downloadViewModel.pauseDownload(it) },
                onResume = { downloadViewModel.resumeDownload(it) },
                onCancel = { downloadViewModel.cancelDownload(it) },
                onDelete = { downloadViewModel.deleteDownload(it) }
            )
        }

        if (needsFirstLaunchLanguage && !isSplashVisible) {
            LanguageSelectionDialog(
                dismissible = false,
                onSelectLanguage = { lang ->
                    LanguageManager.setLanguage(context, lang)
                },
                onDismiss = {}
            )
        }
    }
}

@Composable
private fun BrowserTopBar(
    addressState: TextFieldState,
    isFocused: Boolean,
    onFocusChanged: (Boolean) -> Unit,
    canGoBack: Boolean,
    canGoForward: Boolean,
    isLoading: Boolean,
    hasActiveDownloads: Boolean,
    onHomeClick: () -> Unit,
    onBackClick: () -> Unit,
    onForwardClick: () -> Unit,
    onReloadOrStopClick: () -> Unit,
    onDownloadsClick: () -> Unit,
    onSubmit: () -> Unit
) {
    val strings = LocalAppStrings.current

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onHomeClick,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Home,
                    contentDescription = strings.home
                )
            }

            IconButton(
                onClick = onBackClick,
                enabled = canGoBack,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = strings.back
                )
            }

            if (canGoForward) {
                IconButton(
                    onClick = onForwardClick,
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = strings.forward
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .padding(horizontal = 4.dp),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (addressState.text.isEmpty()) {
                            Text(
                                text = strings.urlPlaceholder,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            state = addressState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { onFocusChanged(it.isFocused) },
                            lineLimits = TextFieldLineLimits.SingleLine,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Go
                            ),
                            onKeyboardAction = { onSubmit() }
                        )
                    }

                    if (isFocused && addressState.text.isNotEmpty()) {
                        IconButton(
                            onClick = { addressState.clearText() },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = strings.clear,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            IconButton(
                onClick = onReloadOrStopClick,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = if (isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                    contentDescription = if (isLoading) strings.stop else strings.reload
                )
            }

            IconButton(
                onClick = onDownloadsClick,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.TopEnd) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = strings.downloads
                    )
                    if (hasActiveDownloads) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                    }
                }
            }
        }
    }
}

package com.idm.mobile.ui.downloads

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.idm.mobile.download.DownloadEntity
import com.idm.mobile.download.DownloadFormatting
import com.idm.mobile.download.DownloadStatus
import com.idm.mobile.ui.browser.LanguageSelectionDialog
import com.idm.mobile.ui.i18n.LanguageManager
import com.idm.mobile.ui.i18n.LocalAppStrings

@Composable
fun DownloadsScreen(
    downloads: List<DownloadEntity>,
    ytDlpVersion: String,
    ytDlpUpdateState: YtDlpUpdateState,
    onRefreshYtDlpVersion: () -> Unit,
    onUpdateYtDlpClick: () -> Unit,
    onClearYtDlpUpdateState: () -> Unit,
    onBack: () -> Unit,
    onPause: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onCancel: (Long) -> Unit,
    onDelete: (DownloadEntity) -> Unit
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    var showUpdateDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }

    LaunchedEffect(showUpdateDialog) {
        if (showUpdateDialog) {
            onRefreshYtDlpVersion()
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = strings.back
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = strings.downloads,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { showLanguageDialog = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Language,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(strings.langCode.uppercase())
                    }
                    TextButton(
                        onClick = { showUpdateDialog = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("yt-dlp")
                    }
                }
            }

            HorizontalDivider(thickness = 0.5.dp)

            if (downloads.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Rounded.DownloadDone,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = strings.noDownloadsTitle,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = strings.noDownloadsDesc,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(
                        items = downloads,
                        key = { it.id }
                    ) { item ->
                        DownloadItemCard(
                            item = item,
                            onPause = { onPause(item.id) },
                            onResume = { onResume(item.id) },
                            onCancel = { onCancel(item.id) },
                            onDelete = { onDelete(item) }
                        )
                    }
                }
            }
        }
    }

    if (showLanguageDialog) {
        LanguageSelectionDialog(
            dismissible = true,
            onSelectLanguage = { lang ->
                LanguageManager.setLanguage(context, lang)
                showLanguageDialog = false
            },
            onDismiss = { showLanguageDialog = false }
        )
    }

    if (showUpdateDialog) {
        AlertDialog(
            onDismissRequest = {
                if (ytDlpUpdateState !is YtDlpUpdateState.Updating) {
                    showUpdateDialog = false
                    onClearYtDlpUpdateState()
                }
            },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = null
                )
            },
            title = { Text(strings.ytDlpEngineTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = strings.currentVersionLabel(ytDlpVersion.ifBlank { strings.preparing }),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = strings.ytDlpUpdateInfoDesc,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    when (ytDlpUpdateState) {
                        YtDlpUpdateState.Idle -> Unit
                        YtDlpUpdateState.Updating -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                                Text(
                                    text = strings.updatingYtDlp,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        is YtDlpUpdateState.Finished -> {
                            Text(
                                text = ytDlpUpdateState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (ytDlpUpdateState.success) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            },
            confirmButton = {
                FilledTonalButton(
                    onClick = onUpdateYtDlpClick,
                    enabled = ytDlpUpdateState !is YtDlpUpdateState.Updating
                ) {
                    Text(strings.updateYtDlpBtn)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showUpdateDialog = false
                        onClearYtDlpUpdateState()
                    },
                    enabled = ytDlpUpdateState !is YtDlpUpdateState.Updating
                ) {
                    Text(strings.close)
                }
            }
        )
    }
}

@Composable
private fun DownloadItemCard(
    item: DownloadEntity,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val status = item.downloadStatus

    val statusLabel = when (status) {
        DownloadStatus.QUEUED -> strings.statusQueued
        DownloadStatus.DOWNLOADING -> strings.statusDownloading
        DownloadStatus.PAUSED -> strings.statusPaused
        DownloadStatus.COMPLETED -> strings.statusCompleted
        DownloadStatus.FAILED -> strings.statusFailed
        DownloadStatus.CANCELLED -> strings.statusCancelled
    }

    val statusContainerColor = when (status) {
        DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.primaryContainer
        DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> MaterialTheme.colorScheme.secondaryContainer
        DownloadStatus.PAUSED -> MaterialTheme.colorScheme.tertiaryContainer
        DownloadStatus.FAILED, DownloadStatus.CANCELLED -> MaterialTheme.colorScheme.errorContainer
    }

    val statusContentColor = when (status) {
        DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.onPrimaryContainer
        DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> MaterialTheme.colorScheme.onSecondaryContainer
        DownloadStatus.PAUSED -> MaterialTheme.colorScheme.onTertiaryContainer
        DownloadStatus.FAILED, DownloadStatus.CANCELLED -> MaterialTheme.colorScheme.onErrorContainer
    }

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = statusContainerColor
                ) {
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = statusContentColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }

                when {
                    item.isAdaptiveMux -> {
                        Text(
                            text = strings.fastMp4Threads(item.threadCount),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    item.isYtDlp -> {
                        val badgeExt = if (item.ytdlpAudioFormat.isNotBlank()) {
                            item.ytdlpAudioFormat.uppercase()
                        } else {
                            "MP4"
                        }
                        Text(
                            text = "yt-dlp • $badgeExt",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    item.isHls -> {
                        Text(
                            text = strings.hlsThreads(item.threadCount),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    item.threadCount > 1 && item.supportsRange -> {
                        Text(
                            text = strings.rangeThreads(item.threadCount),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    status == DownloadStatus.DOWNLOADING -> {
                        Text(
                            text = strings.singleThread,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = item.fileName,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(8.dp))

            val isRemuxing = (item.isHls || item.isYtDlp || item.isAdaptiveMux) &&
                status == DownloadStatus.DOWNLOADING &&
                (item.phaseLabel.contains("birleştiriliyor", ignoreCase = true) ||
                    item.phaseLabel.contains("merging", ignoreCase = true) ||
                    item.phaseLabel.contains("dönüştürülüyor", ignoreCase = true) ||
                    item.phaseLabel.contains("converting", ignoreCase = true) ||
                    item.phaseLabel.contains("hazırlanıyor", ignoreCase = true) ||
                    item.phaseLabel.contains("preparing", ignoreCase = true) ||
                    item.phaseLabel.contains("bulunuyor", ignoreCase = true) ||
                    item.phaseLabel.contains("finding", ignoreCase = true))
            val remuxPercent = if (isRemuxing) {
                Regex("""(\d+)\s*%|%\s*(\d+)""").find(item.phaseLabel)?.let { m ->
                    (m.groupValues[1].ifBlank { m.groupValues[2] }).toIntOrNull()
                }
            } else {
                null
            }

            if (status == DownloadStatus.DOWNLOADING || status == DownloadStatus.PAUSED || status == DownloadStatus.QUEUED) {
                if (isRemuxing) {
                    if (remuxPercent != null) {
                        LinearProgressIndicator(
                            progress = { (remuxPercent.coerceIn(0, 100)) / 100f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                        )
                    }
                } else if ((item.isHls && item.totalSegments > 0) ||
                    ((item.isYtDlp || item.isAdaptiveMux) && item.totalSegments == 100) ||
                    item.totalBytes > 0L
                ) {
                    LinearProgressIndicator(
                        progress = { item.progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                    )
                } else if (status == DownloadStatus.DOWNLOADING || status == DownloadStatus.QUEUED) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val infoText = when {
                    status == DownloadStatus.COMPLETED -> {
                        val sizePart = DownloadFormatting.formatBytes(item.totalBytes.coerceAtLeast(item.downloadedBytes))
                        if (item.phaseLabel.isNotBlank()) {
                            "$sizePart • ${item.phaseLabel}"
                        } else {
                            "$sizePart • Downloads"
                        }
                    }
                    isRemuxing -> item.phaseLabel
                    item.isHls && item.phaseLabel.contains("429") -> item.phaseLabel
                    item.isHls && item.totalSegments > 0 -> {
                        val percentText = if (item.progressPercent >= 0) "${item.progressPercent}% • " else ""
                        val bytesPart = if (item.downloadedBytes > 0L) {
                            " (${DownloadFormatting.formatBytes(item.downloadedBytes)})"
                        } else {
                            ""
                        }
                        "$percentText${strings.segmentProgress(item.downloadedSegments, item.totalSegments)}$bytesPart"
                    }
                    item.isYtDlp || item.isAdaptiveMux -> {
                        val phasePart = item.phaseLabel.takeIf { it.isNotBlank() }.orEmpty()
                        val percentText = if (item.progressPercent > 0) "${item.progressPercent}%" else ""
                        listOf(phasePart, percentText)
                            .filter { it.isNotBlank() }
                            .joinToString(" • ")
                            .ifBlank { strings.statusDownloading }
                    }
                    else -> {
                        val sizeInfo = if (item.totalBytes > 0L) {
                            "${DownloadFormatting.formatBytes(item.downloadedBytes)} / ${DownloadFormatting.formatBytes(item.totalBytes)}"
                        } else {
                            DownloadFormatting.formatBytes(item.downloadedBytes)
                        }
                        val percentText = if (item.progressPercent >= 0) "${item.progressPercent}% • " else ""
                        "$percentText$sizeInfo"
                    }
                }
                Text(
                    text = infoText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (status == DownloadStatus.DOWNLOADING && !isRemuxing && item.speedBytesPerSec > 0L) {
                    Text(
                        text = DownloadFormatting.formatSpeed(item.speedBytesPerSec),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (status == DownloadStatus.FAILED && !item.errorMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = item.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (status) {
                    DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> {
                        FilledTonalButton(
                            onClick = onPause,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(strings.pause)
                        }
                        OutlinedButton(
                            onClick = onCancel,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(strings.cancel)
                        }
                    }

                    DownloadStatus.PAUSED -> {
                        FilledTonalButton(
                            onClick = onResume,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(strings.resume)
                        }
                        OutlinedButton(
                            onClick = onDelete,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(strings.delete)
                        }
                    }

                    DownloadStatus.FAILED, DownloadStatus.CANCELLED -> {
                        FilledTonalButton(
                            onClick = onResume,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(strings.retry)
                        }
                        OutlinedButton(
                            onClick = onDelete,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(strings.delete)
                        }
                    }

                    DownloadStatus.COMPLETED -> {
                        if (item.publicUri.isNotBlank()) {
                            FilledTonalButton(
                                onClick = {
                                    try {
                                        val openIntent = Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(
                                                Uri.parse(item.publicUri),
                                                item.mimeType.substringBefore(';').ifBlank { "video/*" }
                                            )
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(openIntent)
                                    } catch (_: Exception) {
                                        Toast.makeText(
                                            context,
                                            strings.savedInDownloadsToast,
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(strings.open)
                            }
                        }
                        OutlinedButton(
                            onClick = onDelete,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(strings.delete)
                        }
                    }
                }
            }
        }
    }
}

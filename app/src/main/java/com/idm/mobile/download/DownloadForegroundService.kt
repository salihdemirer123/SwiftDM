package com.idm.mobile.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.idm.mobile.MainActivity
import com.idm.mobile.download.hls.HlsDownloadEngine
import com.idm.mobile.download.hls.HlsRemuxer
import com.idm.mobile.download.ytdlp.NewPipeYouTubeExtractor
import com.idm.mobile.download.ytdlp.YtDlpManager
import com.idm.mobile.ui.i18n.LanguageManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class DownloadForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val directEngine = MultiThreadDownloadEngine()
    private val hlsEngine = HlsDownloadEngine(maxConcurrency = HLS_MAX_CONCURRENCY, maxRetries = 4)
    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private val pausedIds = ConcurrentHashMap.newKeySet<Long>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<Long>()

    private lateinit var dao: DownloadDao
    private lateinit var notificationManager: NotificationManager

    override fun onCreate() {
        super.onCreate()
        dao = AppDatabase.getInstance(applicationContext).downloadDao()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        val downloadId = intent.getLongExtra(EXTRA_DOWNLOAD_ID, -1L)

        when (action) {
            ACTION_START, ACTION_RESUME -> {
                if (downloadId > 0L) {
                    val s = LanguageManager.strings(applicationContext)
                    promoteToForeground(s.notifPreparing, "", -1, downloadId)
                    startDownloadJob(downloadId)
                }
            }
            ACTION_PAUSE -> {
                if (downloadId > 0L) {
                    pauseDownload(downloadId)
                }
            }
            ACTION_CANCEL -> {
                if (downloadId > 0L) {
                    cancelDownload(downloadId)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startDownloadJob(downloadId: Long) {
        if (activeJobs[downloadId]?.isActive == true) return
        pausedIds.remove(downloadId)
        cancelledIds.remove(downloadId)

        val job = serviceScope.launch {
            try {
                val initial = dao.getById(downloadId) ?: return@launch
                when {
                    initial.isAdaptiveMux -> runAdaptiveMuxDownload(downloadId, initial)
                    initial.isYtDlp -> runYtDlpDownload(downloadId, initial)
                    initial.isHls -> runHlsDownload(downloadId, initial)
                    else -> runDirectDownload(downloadId, initial)
                }
            } catch (_: CancellationException) {
                if (cancelledIds.remove(downloadId)) {
                    val entity = dao.getById(downloadId)
                    if (entity != null) {
                        deleteTempArtifact(entity.tempFilePath)
                        dao.updateStatus(
                            id = downloadId,
                            status = DownloadStatus.CANCELLED.name,
                            errorMessage = null,
                            speedBytesPerSec = 0L,
                            phaseLabel = "",
                            updatedAt = System.currentTimeMillis()
                        )
                    }
                } else if (pausedIds.remove(downloadId)) {
                    val s = LanguageManager.strings(applicationContext)
                    dao.updateStatus(
                        id = downloadId,
                        status = DownloadStatus.PAUSED.name,
                        errorMessage = null,
                        speedBytesPerSec = 0L,
                        phaseLabel = s.statusPaused,
                        updatedAt = System.currentTimeMillis()
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Download #$downloadId failed", e)
                val s = LanguageManager.strings(applicationContext)
                dao.updateStatus(
                    id = downloadId,
                    status = DownloadStatus.FAILED.name,
                    errorMessage = e.message ?: s.unknownDownloadError,
                    speedBytesPerSec = 0L,
                    phaseLabel = "",
                    updatedAt = System.currentTimeMillis()
                )
            } finally {
                activeJobs.remove(downloadId)
                stopForegroundIfIdle()
            }
        }

        activeJobs[downloadId] = job
    }

    private suspend fun runDirectDownload(downloadId: Long, initial: DownloadEntity) {
        val tempDir = File(cacheDir, "downloads").apply { mkdirs() }
        val partFile = if (initial.tempFilePath.isNotBlank()) {
            File(initial.tempFilePath)
        } else {
            File(tempDir, "${downloadId}_${initial.fileName}.part")
        }

        val s = LanguageManager.strings(applicationContext)
        dao.update(
            initial.copy(
                status = DownloadStatus.DOWNLOADING.name,
                tempFilePath = partFile.absolutePath,
                errorMessage = null,
                phaseLabel = s.phaseDownloading,
                updatedAt = System.currentTimeMillis()
            )
        )

        val probe = if (initial.totalBytes > 0L && initial.chunksState.isNotBlank()) {
            ServerProbeResult(
                totalBytes = initial.totalBytes,
                supportsRange = initial.supportsRange,
                contentType = initial.mimeType
            )
        } else {
            directEngine.probeServer(
                url = initial.url,
                cookie = initial.cookie,
                userAgent = initial.userAgent,
                referer = initial.referer
            )
        }

        val resolvedTotal = if (probe.totalBytes > 0L) probe.totalBytes else initial.totalBytes
        val resolvedMime = probe.contentType.ifBlank { initial.mimeType }
        val threadCount = directEngine.chooseThreadCount(resolvedTotal, probe.supportsRange)

        val updatedEntity = (dao.getById(downloadId) ?: initial).copy(
            totalBytes = resolvedTotal,
            mimeType = resolvedMime,
            supportsRange = probe.supportsRange,
            threadCount = threadCount,
            status = DownloadStatus.DOWNLOADING.name,
            tempFilePath = partFile.absolutePath,
            phaseLabel = s.phaseDownloading,
            updatedAt = System.currentTimeMillis()
        )
        dao.update(updatedEntity)

        val progressCallback: suspend (Long, Long, String) -> Unit = { downloaded, speed, chunks ->
            val curS = LanguageManager.strings(applicationContext)
            val percent = if (resolvedTotal > 0L) {
                ((downloaded * 100L) / resolvedTotal).toInt().coerceIn(0, 100)
            } else {
                -1
            }
            dao.updateProgress(
                id = downloadId,
                downloadedBytes = downloaded,
                speedBytesPerSec = speed,
                chunksState = chunks,
                updatedAt = System.currentTimeMillis()
            )

            val sizeText = if (resolvedTotal > 0L) {
                "${DownloadFormatting.formatBytes(downloaded)} / ${DownloadFormatting.formatBytes(resolvedTotal)}"
            } else {
                DownloadFormatting.formatBytes(downloaded)
            }
            val detailText = buildString {
                if (percent >= 0) append("$percent% • ")
                append(sizeText)
                if (speed > 0L) append(" • ${DownloadFormatting.formatSpeed(speed)}")
                if (threadCount > 1) append(" ${curS.threadsParen(threadCount)}")
            }
            notificationManager.notify(
                FOREGROUND_NOTIFICATION_ID,
                buildProgressNotification(updatedEntity.fileName, detailText, percent, downloadId)
            )
        }

        if (probe.supportsRange && resolvedTotal > 0L && threadCount > 1) {
            directEngine.downloadMultiThread(
                url = updatedEntity.url,
                cookie = updatedEntity.cookie,
                userAgent = updatedEntity.userAgent,
                referer = updatedEntity.referer,
                targetFile = partFile,
                totalBytes = resolvedTotal,
                threadCount = threadCount,
                existingChunksState = updatedEntity.chunksState,
                onProgress = progressCallback
            )
        } else {
            directEngine.downloadSingleThread(
                url = updatedEntity.url,
                cookie = updatedEntity.cookie,
                userAgent = updatedEntity.userAgent,
                referer = updatedEntity.referer,
                targetFile = partFile,
                onProgress = progressCallback
            )
        }

        val publicUri = MediaStoreExporter.exportToPublicDownloads(
            context = applicationContext,
            sourceFile = partFile,
            fileName = updatedEntity.fileName,
            mimeType = resolvedMime
        )
        val finalSize = partFile.length()
        partFile.delete()

        val finishedEntity = (dao.getById(downloadId) ?: updatedEntity).copy(
            totalBytes = if (resolvedTotal > 0L) resolvedTotal else finalSize,
            downloadedBytes = if (resolvedTotal > 0L) resolvedTotal else finalSize,
            speedBytesPerSec = 0L,
            status = DownloadStatus.COMPLETED.name,
            publicUri = publicUri.toString(),
            phaseLabel = "",
            errorMessage = null,
            updatedAt = System.currentTimeMillis()
        )
        dao.update(finishedEntity)
        postCompletionNotification(
            downloadId = downloadId,
            fileName = finishedEntity.fileName,
            sizeBytes = finalSize,
            publicUri = publicUri,
            mimeType = resolvedMime
        )
    }

    private suspend fun runHlsDownload(downloadId: Long, initial: DownloadEntity) {
        val workDir = if (initial.tempFilePath.isNotBlank()) {
            File(initial.tempFilePath)
        } else {
            File(File(cacheDir, "hls_downloads"), "job_$downloadId")
        }.apply { mkdirs() }

        val s = LanguageManager.strings(applicationContext)
        val updatedEntity = initial.copy(
            status = DownloadStatus.DOWNLOADING.name,
            tempFilePath = workDir.absolutePath,
            threadCount = HLS_MAX_CONCURRENCY,
            errorMessage = null,
            phaseLabel = s.phaseParsingPlaylist,
            updatedAt = System.currentTimeMillis()
        )
        dao.update(updatedEntity)

        notificationManager.notify(
            FOREGROUND_NOTIFICATION_ID,
            buildProgressNotification(updatedEntity.fileName, s.phaseParsingPlaylist, -1, downloadId)
        )

        val outputBaseName = updatedEntity.fileName.substringBeforeLast('.', updatedEntity.fileName)
        val exportResult = hlsEngine.downloadAndRemuxToDownloads(
            context = applicationContext,
            playlistUrl = updatedEntity.url,
            audioPlaylistUrl = updatedEntity.audioUrl.ifBlank { null },
            cookie = updatedEntity.cookie,
            userAgent = updatedEntity.userAgent,
            referer = updatedEntity.referer,
            workDir = workDir,
            outputBaseName = outputBaseName,
            onProgress = { progress ->
                val curS = LanguageManager.strings(applicationContext)
                val isRemuxing = progress.remuxPercent >= 0 ||
                    progress.phase.contains("birleştiriliyor", ignoreCase = true) ||
                    progress.phase.contains("merging", ignoreCase = true)
                val percent = when {
                    progress.remuxPercent >= 0 -> progress.remuxPercent.coerceIn(0, 100)
                    progress.totalSegments > 0 ->
                        ((progress.downloadedSegments * 100) / progress.totalSegments).coerceIn(0, 100)
                    else -> -1
                }
                dao.updateHlsProgress(
                    id = downloadId,
                    downloadedSegments = progress.downloadedSegments,
                    totalSegments = progress.totalSegments,
                    downloadedBytes = progress.downloadedBytes,
                    speedBytesPerSec = progress.speedBytesPerSec,
                    threadCount = progress.activeThreads,
                    phaseLabel = progress.phase,
                    updatedAt = System.currentTimeMillis()
                )

                val detailText = when {
                    isRemuxing -> progress.phase
                    progress.phase.contains("429") -> progress.phase
                    else -> buildString {
                        if (percent >= 0) append("$percent% • ")
                        append(curS.segmentProgress(progress.downloadedSegments, progress.totalSegments))
                        if (progress.speedBytesPerSec > 0L) {
                            append(" • ${DownloadFormatting.formatSpeed(progress.speedBytesPerSec)}")
                        }
                        append(" ${curS.threadsParen(progress.activeThreads)}")
                    }
                }
                notificationManager.notify(
                    FOREGROUND_NOTIFICATION_ID,
                    buildProgressNotification(
                        title = updatedEntity.fileName,
                        detail = detailText,
                        percent = percent,
                        downloadId = downloadId
                    )
                )
            }
        )

        // Clean up temporary segment folder completely after direct export
        workDir.deleteRecursively()

        val latest = dao.getById(downloadId) ?: updatedEntity
        val finalSize = exportResult.fileSizeBytes.coerceAtLeast(latest.downloadedBytes)
        val finishedEntity = latest.copy(
            fileName = exportResult.fileName,
            mimeType = exportResult.mimeType,
            totalBytes = finalSize,
            downloadedBytes = finalSize,
            speedBytesPerSec = 0L,
            status = DownloadStatus.COMPLETED.name,
            publicUri = exportResult.publicUri.toString(),
            tempFilePath = "",
            phaseLabel = if (exportResult.usedTsFallback) s.phaseTsFallbackSaved else "",
            errorMessage = null,
            updatedAt = System.currentTimeMillis()
        )
        dao.update(finishedEntity)
        postCompletionNotification(
            downloadId = downloadId,
            fileName = finishedEntity.fileName,
            sizeBytes = finalSize,
            publicUri = exportResult.publicUri,
            mimeType = exportResult.mimeType
        )
    }

    private suspend fun runAdaptiveMuxDownload(downloadId: Long, initial: DownloadEntity) {
        val workDir = if (initial.tempFilePath.isNotBlank()) {
            File(initial.tempFilePath)
        } else {
            File(File(cacheDir, "mux_downloads"), "job_$downloadId")
        }.apply { mkdirs() }

        val videoFile = File(workDir, "video.mp4")
        val audioFile = File(workDir, "audio.m4a")

        val s = LanguageManager.strings(applicationContext)
        val updatedEntity = initial.copy(
            status = DownloadStatus.DOWNLOADING.name,
            tempFilePath = workDir.absolutePath,
            threadCount = 8,
            supportsRange = true,
            errorMessage = null,
            phaseLabel = s.phaseDownloadingVideo,
            updatedAt = System.currentTimeMillis()
        )
        dao.update(updatedEntity)

        notificationManager.notify(
            FOREGROUND_NOTIFICATION_ID,
            buildProgressNotification(updatedEntity.fileName, s.notifConnecting, -1, downloadId)
        )

        // Phase 1: Multi-thread Video download (0% -> 78%)
        val videoProbe = directEngine.probeServer(
            url = updatedEntity.url,
            cookie = updatedEntity.cookie,
            userAgent = updatedEntity.userAgent,
            referer = updatedEntity.referer
        )
        val videoTotal = videoProbe.totalBytes
        val videoThreads = directEngine.chooseThreadCount(videoTotal, videoProbe.supportsRange)

        val videoProgress: suspend (Long, Long, String) -> Unit = { downloaded, speed, _ ->
            val curS = LanguageManager.strings(applicationContext)
            val rawPct = if (videoTotal > 0L) ((downloaded * 100L) / videoTotal).toInt().coerceIn(0, 100) else 0
            val mappedPct = (rawPct * 78) / 100
            dao.updateYtDlpProgress(
                id = downloadId,
                percent = mappedPct,
                downloadedBytes = downloaded,
                totalBytes = videoTotal,
                speedBytesPerSec = speed,
                phaseLabel = curS.phaseDownloadingVideo,
                updatedAt = System.currentTimeMillis()
            )
            val detail = buildString {
                append("${curS.phaseDownloadingVideo} • $mappedPct%")
                if (speed > 0L) append(" • ${DownloadFormatting.formatSpeed(speed)}")
                if (videoThreads > 1) append(" ${curS.threadsParen(videoThreads)}")
            }
            notificationManager.notify(
                FOREGROUND_NOTIFICATION_ID,
                buildProgressNotification(updatedEntity.fileName, detail, mappedPct, downloadId)
            )
        }

        if (videoProbe.supportsRange && videoTotal > 0L && videoThreads > 1) {
            directEngine.downloadMultiThread(
                url = updatedEntity.url,
                cookie = updatedEntity.cookie,
                userAgent = updatedEntity.userAgent,
                referer = updatedEntity.referer,
                targetFile = videoFile,
                totalBytes = videoTotal,
                threadCount = videoThreads,
                existingChunksState = "",
                onProgress = videoProgress
            )
        } else {
            directEngine.downloadSingleThread(
                url = updatedEntity.url,
                cookie = updatedEntity.cookie,
                userAgent = updatedEntity.userAgent,
                referer = updatedEntity.referer,
                targetFile = videoFile,
                onProgress = videoProgress
            )
        }

        // Phase 2: Multi-thread Audio download (78% -> 92%)
        val audioProbe = directEngine.probeServer(
            url = updatedEntity.audioUrl,
            cookie = updatedEntity.cookie,
            userAgent = updatedEntity.userAgent,
            referer = updatedEntity.referer
        )
        val audioTotal = audioProbe.totalBytes
        val audioThreads = directEngine.chooseThreadCount(audioTotal, audioProbe.supportsRange)

        val audioProgress: suspend (Long, Long, String) -> Unit = { downloaded, speed, _ ->
            val curS = LanguageManager.strings(applicationContext)
            val rawPct = if (audioTotal > 0L) ((downloaded * 100L) / audioTotal).toInt().coerceIn(0, 100) else 50
            val mappedPct = 78 + (rawPct * 14) / 100
            dao.updateYtDlpProgress(
                id = downloadId,
                percent = mappedPct,
                downloadedBytes = (videoTotal.coerceAtLeast(0L)) + downloaded,
                totalBytes = (videoTotal.coerceAtLeast(0L)) + (audioTotal.coerceAtLeast(0L)),
                speedBytesPerSec = speed,
                phaseLabel = curS.phaseDownloadingAudio,
                updatedAt = System.currentTimeMillis()
            )
            val detail = buildString {
                append("${curS.phaseDownloadingAudio} • $mappedPct%")
                if (speed > 0L) append(" • ${DownloadFormatting.formatSpeed(speed)}")
            }
            notificationManager.notify(
                FOREGROUND_NOTIFICATION_ID,
                buildProgressNotification(updatedEntity.fileName, detail, mappedPct, downloadId)
            )
        }

        if (audioProbe.supportsRange && audioTotal > 0L && audioThreads > 1) {
            directEngine.downloadMultiThread(
                url = updatedEntity.audioUrl,
                cookie = updatedEntity.cookie,
                userAgent = updatedEntity.userAgent,
                referer = updatedEntity.referer,
                targetFile = audioFile,
                totalBytes = audioTotal,
                threadCount = audioThreads,
                existingChunksState = "",
                onProgress = audioProgress
            )
        } else {
            directEngine.downloadSingleThread(
                url = updatedEntity.audioUrl,
                cookie = updatedEntity.cookie,
                userAgent = updatedEntity.userAgent,
                referer = updatedEntity.referer,
                targetFile = audioFile,
                onProgress = audioProgress
            )
        }

        // Phase 3: Native Android MediaMuxer remux directly into public Downloads (92% -> 100%)
        val curStrings = LanguageManager.strings(applicationContext)
        dao.updateYtDlpProgress(
            id = downloadId,
            percent = 94,
            downloadedBytes = videoFile.length() + audioFile.length(),
            totalBytes = videoFile.length() + audioFile.length(),
            speedBytesPerSec = 0L,
            phaseLabel = curStrings.phaseMergingMp4,
            updatedAt = System.currentTimeMillis()
        )
        notificationManager.notify(
            FOREGROUND_NOTIFICATION_ID,
            buildProgressNotification(updatedEntity.fileName, curStrings.phaseMergingMp4, -1, downloadId)
        )

        val outputBaseName = updatedEntity.fileName.substringBeforeLast('.', updatedEntity.fileName)
        val exportResult = HlsRemuxer.muxAdaptiveStreamsDirectlyToDownloads(
            context = applicationContext,
            workDir = workDir,
            videoFile = videoFile,
            audioFile = audioFile,
            outputBaseName = outputBaseName,
            onRemuxProgress = { pct ->
                val mapped = 92 + (pct * 8) / 100
                serviceScope.launch {
                    val s2 = LanguageManager.strings(applicationContext)
                    dao.updateYtDlpProgress(
                        id = downloadId,
                        percent = mapped.coerceIn(92, 99),
                        downloadedBytes = videoFile.length() + audioFile.length(),
                        totalBytes = videoFile.length() + audioFile.length(),
                        speedBytesPerSec = 0L,
                        phaseLabel = s2.phaseMergingMp4Pct(pct),
                        updatedAt = System.currentTimeMillis()
                    )
                }
            }
        )

        workDir.deleteRecursively()

        val latest = dao.getById(downloadId) ?: updatedEntity
        val finalSize = exportResult.fileSizeBytes.coerceAtLeast(videoFile.length())
        val finishedEntity = latest.copy(
            fileName = exportResult.fileName,
            mimeType = exportResult.mimeType,
            totalBytes = finalSize,
            downloadedBytes = finalSize,
            downloadedSegments = 100,
            totalSegments = 100,
            speedBytesPerSec = 0L,
            status = DownloadStatus.COMPLETED.name,
            publicUri = exportResult.publicUri.toString(),
            tempFilePath = "",
            phaseLabel = "",
            errorMessage = null,
            updatedAt = System.currentTimeMillis()
        )
        dao.update(finishedEntity)
        postCompletionNotification(
            downloadId = downloadId,
            fileName = finishedEntity.fileName,
            sizeBytes = finalSize,
            publicUri = exportResult.publicUri,
            mimeType = exportResult.mimeType
        )
    }

    private suspend fun runYtDlpDownload(downloadId: Long, initial: DownloadEntity) {
        // Hybrid YouTube Fast-Path: if user tapped a 0-ms Quick Preset on YouTube (not MP3),
        // resolve via NewPipeExtractor (~1.5s) and hand off to 8-thread OkHttp + MediaMuxer!
        if (YtDlpManager.isYouTubeUrl(initial.url) &&
            !initial.ytdlpAudioFormat.equals("mp3", ignoreCase = true)
        ) {
            val fastMatched = tryResolveYouTubeFastPath(downloadId, initial)
            if (fastMatched != null) {
                if (fastMatched.isAdaptiveMux) {
                    runAdaptiveMuxDownload(downloadId, fastMatched)
                } else {
                    runDirectDownload(downloadId, fastMatched)
                }
                return
            }
        }

        val workDir = if (initial.tempFilePath.isNotBlank()) {
            File(initial.tempFilePath)
        } else {
            File(File(cacheDir, "ytdlp_downloads"), "job_$downloadId")
        }.apply { mkdirs() }

        var currentTitleName = initial.fileName
        var titleUpdatedFromStream = false

        val s = LanguageManager.strings(applicationContext)
        val updatedEntity = initial.copy(
            status = DownloadStatus.DOWNLOADING.name,
            tempFilePath = workDir.absolutePath,
            errorMessage = null,
            phaseLabel = s.phaseFindingVideo,
            updatedAt = System.currentTimeMillis()
        )
        dao.update(updatedEntity)

        notificationManager.notify(
            FOREGROUND_NOTIFICATION_ID,
            buildProgressNotification(currentTitleName, s.phaseFindingVideo, -1, downloadId)
        )

        val result = YtDlpManager.download(
            context = applicationContext,
            url = updatedEntity.url,
            formatSelector = updatedEntity.ytdlpFormat,
            audioFormat = updatedEntity.ytdlpAudioFormat,
            workDir = workDir,
            processId = "ytdlp_job_$downloadId",
            onProgress = { progress ->
                if (!titleUpdatedFromStream && !progress.resolvedTitle.isNullOrBlank()) {
                    val ext = updatedEntity.fileName.substringAfterLast('.', "mp4")
                    val resolvedName = "${progress.resolvedTitle}.$ext"
                    currentTitleName = resolvedName
                    titleUpdatedFromStream = true
                    serviceScope.launch {
                        dao.updateFileName(downloadId, resolvedName, System.currentTimeMillis())
                    }
                }

                val isProcessing = progress.phase.contains("birleştiriliyor", ignoreCase = true) ||
                    progress.phase.contains("dönüştürülüyor", ignoreCase = true) ||
                    progress.phase.contains("merging", ignoreCase = true) ||
                    progress.phase.contains("converting", ignoreCase = true)
                serviceScope.launch {
                    dao.updateYtDlpProgress(
                        id = downloadId,
                        percent = progress.percent.coerceAtLeast(0),
                        downloadedBytes = progress.downloadedBytes,
                        totalBytes = progress.totalBytes,
                        speedBytesPerSec = progress.speedBytesPerSec,
                        phaseLabel = progress.phase,
                        updatedAt = System.currentTimeMillis()
                    )
                }
                val detailText = if (isProcessing) {
                    progress.phase
                } else {
                    buildString {
                        append(progress.phase)
                        if (progress.percent > 0) append(" • %${progress.percent}")
                        if (progress.speedBytesPerSec > 0L) {
                            append(" • ${DownloadFormatting.formatSpeed(progress.speedBytesPerSec)}")
                        }
                    }
                }
                notificationManager.notify(
                    FOREGROUND_NOTIFICATION_ID,
                    buildProgressNotification(
                        title = currentTitleName,
                        detail = detailText,
                        percent = if (isProcessing) -1 else progress.percent,
                        downloadId = downloadId
                    )
                )
            }
        )

        val baseForExport = result.resolvedTitle?.takeIf { it.isNotBlank() }
            ?: currentTitleName.substringBeforeLast('.', currentTitleName)
        val finalFileName = "${baseForExport}.${result.fileExtension}"
        val finalSize = result.outputFile.length()
        val publicUri = MediaStoreExporter.exportToPublicDownloads(
            context = applicationContext,
            sourceFile = result.outputFile,
            fileName = finalFileName,
            mimeType = result.mimeType
        )
        workDir.deleteRecursively()

        val latest = dao.getById(downloadId) ?: updatedEntity
        val finishedEntity = latest.copy(
            fileName = finalFileName,
            mimeType = result.mimeType,
            totalBytes = finalSize,
            downloadedBytes = finalSize,
            downloadedSegments = 100,
            totalSegments = 100,
            speedBytesPerSec = 0L,
            status = DownloadStatus.COMPLETED.name,
            publicUri = publicUri.toString(),
            tempFilePath = "",
            phaseLabel = "",
            errorMessage = null,
            updatedAt = System.currentTimeMillis()
        )
        dao.update(finishedEntity)
        postCompletionNotification(
            downloadId = downloadId,
            fileName = finishedEntity.fileName,
            sizeBytes = finalSize,
            publicUri = publicUri,
            mimeType = result.mimeType
        )
    }

    private suspend fun tryResolveYouTubeFastPath(
        downloadId: Long,
        initial: DownloadEntity
    ): DownloadEntity? {
        return try {
            val s = LanguageManager.strings(applicationContext)
            notificationManager.notify(
                FOREGROUND_NOTIFICATION_ID,
                buildProgressNotification(initial.fileName, s.phaseFindingVideo, -1, downloadId)
            )
            val info = NewPipeYouTubeExtractor.extractYouTubeInfo(initial.url)
            val cleanTitle = info.title
                .replace(Regex("[^\\p{L}\\p{N}._\\- ]"), "_")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(70)
                .ifBlank { "YouTube_Video" }

            val isM4aAudio = initial.ytdlpAudioFormat.equals("m4a", ignoreCase = true)
            val chosen = if (isM4aAudio) {
                info.options.firstOrNull { it.isAudioOnly && it.audioFormat == "m4a" && it.directUrl.isNotBlank() }
            } else {
                val maxHeightMatch = Regex("""height<=(\d+)""").find(initial.ytdlpFormat)
                val targetMaxHeight = maxHeightMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
                val videoOpts = info.options.filter { !it.isAudioOnly && it.directUrl.isNotBlank() }
                if (targetMaxHeight != null) {
                    videoOpts.firstOrNull { opt ->
                        val h = Regex("""(\d+)p""").find(opt.label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                        h in 1..targetMaxHeight
                    } ?: videoOpts.lastOrNull()
                } else {
                    videoOpts.firstOrNull()
                }
            } ?: return null

            val ext = chosen.extension.ifBlank { if (isM4aAudio) "m4a" else "mp4" }
            val qTag = if (isM4aAudio) "" else {
                val q = Regex("""(\d+p)""").find(chosen.label)?.groupValues?.getOrNull(1)
                if (!q.isNullOrBlank()) "_$q" else ""
            }
            val resolvedFileName = "${cleanTitle}${qTag}.$ext"

            val upgraded = if (chosen.directAudioUrl.isNotBlank()) {
                initial.copy(
                    fileName = resolvedFileName,
                    url = chosen.directUrl,
                    audioUrl = chosen.directAudioUrl,
                    mimeType = "video/mp4",
                    totalBytes = chosen.estimatedBytes,
                    downloadType = DownloadEntity.TYPE_ADAPTIVE_MUX,
                    tempFilePath = "",
                    updatedAt = System.currentTimeMillis()
                )
            } else {
                initial.copy(
                    fileName = resolvedFileName,
                    url = chosen.directUrl,
                    audioUrl = "",
                    mimeType = if (isM4aAudio) "audio/mp4" else "video/mp4",
                    totalBytes = chosen.estimatedBytes,
                    downloadType = DownloadEntity.TYPE_DIRECT,
                    tempFilePath = "",
                    updatedAt = System.currentTimeMillis()
                )
            }
            dao.update(upgraded)
            Log.i(TAG, "YouTube Quick Preset upgraded to fast-path (${upgraded.downloadType}): $resolvedFileName")
            upgraded
        } catch (e: Exception) {
            Log.w(TAG, "YouTube fast-path fallback to yt-dlp: ${e.message}")
            null
        }
    }

    private fun replaceExtension(fileName: String, newExt: String): String {
        val base = fileName.substringBeforeLast('.', fileName)
        return "$base.$newExt"
    }

    private fun deleteTempArtifact(path: String) {
        if (path.isBlank()) return
        val file = File(path)
        if (file.isDirectory) {
            file.deleteRecursively()
        } else {
            file.delete()
        }
    }

    private fun pauseDownload(downloadId: Long) {
        pausedIds.add(downloadId)
        val job = activeJobs[downloadId]
        if (job != null && job.isActive) {
            job.cancel()
        } else {
            serviceScope.launch {
                val s = LanguageManager.strings(applicationContext)
                dao.updateStatus(
                    id = downloadId,
                    status = DownloadStatus.PAUSED.name,
                    errorMessage = null,
                    speedBytesPerSec = 0L,
                    phaseLabel = s.statusPaused,
                    updatedAt = System.currentTimeMillis()
                )
                stopForegroundIfIdle()
            }
        }
    }

    private fun cancelDownload(downloadId: Long) {
        cancelledIds.add(downloadId)
        val job = activeJobs[downloadId]
        if (job != null && job.isActive) {
            job.cancel()
        } else {
            serviceScope.launch {
                val entity = dao.getById(downloadId)
                if (entity != null) {
                    deleteTempArtifact(entity.tempFilePath)
                }
                dao.updateStatus(
                    id = downloadId,
                    status = DownloadStatus.CANCELLED.name,
                    errorMessage = null,
                    speedBytesPerSec = 0L,
                    phaseLabel = "",
                    updatedAt = System.currentTimeMillis()
                )
                stopForegroundIfIdle()
            }
        }
    }

    private fun stopForegroundIfIdle() {
        if (activeJobs.isEmpty()) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun promoteToForeground(title: String, detail: String, percent: Int, downloadId: Long) {
        val notification = buildProgressNotification(title, detail, percent, downloadId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    private fun buildProgressNotification(
        title: String,
        detail: String,
        percent: Int,
        downloadId: Long
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = PendingIntent.getService(
            this,
            (downloadId * 10 + 1).toInt(),
            Intent(this, DownloadForegroundService::class.java).apply {
                action = ACTION_PAUSE
                putExtra(EXTRA_DOWNLOAD_ID, downloadId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = PendingIntent.getService(
            this,
            (downloadId * 10 + 2).toInt(),
            Intent(this, DownloadForegroundService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_DOWNLOAD_ID, downloadId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val s = LanguageManager.strings(applicationContext)
        return NotificationCompat.Builder(this, CHANNEL_PROGRESS_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(detail.ifBlank { s.notifConnecting })
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent.coerceAtLeast(0), percent < 0)
            .addAction(android.R.drawable.ic_media_pause, s.pause, pauseIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, s.cancel, cancelIntent)
            .build()
    }

    private fun postCompletionNotification(
        downloadId: Long,
        fileName: String,
        sizeBytes: Long,
        publicUri: Uri,
        mimeType: String
    ) {
        val s = LanguageManager.strings(applicationContext)
        val cleanMime = mimeType.substringBefore(';').trim().ifBlank { "video/*" }
        val openFileIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(publicUri, cleanMime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            COMPLETION_NOTIFICATION_BASE_ID + downloadId.toInt(),
            openFileIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_DONE_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(s.notifDoneTitle)
            .setContentText(s.notifDoneBody(fileName, DownloadFormatting.formatBytes(sizeBytes)))
            .setContentIntent(contentPendingIntent)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(COMPLETION_NOTIFICATION_BASE_ID + downloadId.toInt(), notification)
    }

    private fun ensureNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val s = LanguageManager.strings(applicationContext)
            val progressChannel = NotificationChannel(
                CHANNEL_PROGRESS_ID,
                s.notifActiveChannel,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = s.notifActiveChannelDesc
            }
            val doneChannel = NotificationChannel(
                CHANNEL_DONE_ID,
                s.notifDoneChannel,
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = s.notifDoneChannelDesc
            }
            notificationManager.createNotificationChannel(progressChannel)
            notificationManager.createNotificationChannel(doneChannel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "DownloadFgService"
        private const val HLS_MAX_CONCURRENCY = 8
        private const val CHANNEL_PROGRESS_ID = "idm_downloads_progress"
        private const val CHANNEL_DONE_ID = "idm_downloads_done"
        private const val FOREGROUND_NOTIFICATION_ID = 1001
        private const val COMPLETION_NOTIFICATION_BASE_ID = 2000

        const val ACTION_START = "com.idm.mobile.action.START_DOWNLOAD"
        const val ACTION_PAUSE = "com.idm.mobile.action.PAUSE_DOWNLOAD"
        const val ACTION_RESUME = "com.idm.mobile.action.RESUME_DOWNLOAD"
        const val ACTION_CANCEL = "com.idm.mobile.action.CANCEL_DOWNLOAD"
        const val EXTRA_DOWNLOAD_ID = "extra_download_id"

        fun start(context: Context, downloadId: Long) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_DOWNLOAD_ID, downloadId)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun resume(context: Context, downloadId: Long) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_RESUME
                putExtra(EXTRA_DOWNLOAD_ID, downloadId)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun pause(context: Context, downloadId: Long) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_PAUSE
                putExtra(EXTRA_DOWNLOAD_ID, downloadId)
            }
            context.startService(intent)
        }

        fun cancel(context: Context, downloadId: Long) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_DOWNLOAD_ID, downloadId)
            }
            context.startService(intent)
        }
    }
}

package com.idm.mobile.download.hls

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.idm.mobile.download.MediaStoreExporter
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.nio.ByteBuffer

data class HlsExportResult(
    val publicUri: Uri,
    val fileName: String,
    val mimeType: String,
    val fileSizeBytes: Long,
    val usedTsFallback: Boolean
)

object HlsRemuxer {

    private const val TAG = "HlsRemuxer"
    private const val DEFAULT_BUFFER_SIZE = 2 * 1024 * 1024 // 2 MB for high-bitrate keyframes

    fun remuxDirectlyToDownloads(
        context: Context,
        workDir: File,
        outputBaseName: String,
        videoSegmentFiles: List<File>,
        initMapFile: File?,
        isFmp4: Boolean,
        totalDurationSec: Double,
        audioSegmentFiles: List<File> = emptyList(),
        audioInitMapFile: File? = null,
        onRemuxProgress: (Int) -> Unit = {}
    ): HlsExportResult {
        val rawVideoExt = if (isFmp4) "mp4" else "ts"
        val rawVideoFile = File(workDir, "combined_video.$rawVideoExt")
        concatenateFiles(
            files = buildList {
                if (initMapFile != null && initMapFile.exists()) add(initMapFile)
                addAll(videoSegmentFiles)
            },
            destination = rawVideoFile
        )

        val rawAudioFile: File? = if (audioSegmentFiles.isNotEmpty()) {
            val audioExt = if (audioInitMapFile != null) "mp4" else "ts"
            File(workDir, "combined_audio.$audioExt").also { dest ->
                concatenateFiles(
                    files = buildList {
                        if (audioInitMapFile != null && audioInitMapFile.exists()) add(audioInitMapFile)
                        addAll(audioSegmentFiles)
                    },
                    destination = dest
                )
            }
        } else {
            null
        }

        val targetMp4Name = "$outputBaseName.mp4"

        // Primary path: Bundled FFmpeg (-c copy -bsf:a aac_adtstoasc -movflags +faststart).
        // Preserves H.264/HEVC B-frames (smooth FPS!) and converts MPEG-TS ADTS AAC audio so EVERY player has sound!
        val ffmpegOutput = File(workDir, "ffmpeg_remuxed.mp4")
        if (tryRemuxWithBundledFFmpeg(
                context = context,
                videoInput = rawVideoFile,
                audioInput = rawAudioFile,
                outputFile = ffmpegOutput,
                useAacAdtsFilter = !isFmp4,
                totalDurationSec = totalDurationSec,
                onRemuxProgress = onRemuxProgress
            )
        ) {
            rawVideoFile.delete()
            rawAudioFile?.delete()
            val finalSize = ffmpegOutput.length()
            val publicUri = MediaStoreExporter.exportToPublicDownloads(
                context = context,
                sourceFile = ffmpegOutput,
                fileName = targetMp4Name,
                mimeType = "video/mp4"
            )
            ffmpegOutput.delete()
            onRemuxProgress(100)
            Log.i(TAG, "FFmpeg HLS remux succeeded cleanly: $targetMp4Name ($finalSize bytes)")
            return HlsExportResult(
                publicUri = publicUri,
                fileName = targetMp4Name,
                mimeType = "video/mp4",
                fileSizeBytes = finalSize,
                usedTsFallback = false
            )
        }
        ffmpegOutput.delete()

        // Secondary fallback: Android native MediaExtractor + MediaMuxer (with B-frame PTS preserved!)
        val inputs = buildList {
            add(rawVideoFile)
            if (rawAudioFile != null) add(rawAudioFile)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, targetMp4Name)
                put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val pendingUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (pendingUri != null) {
                try {
                    val finalSize: Long
                    resolver.openFileDescriptor(pendingUri, "rw")?.use { pfd ->
                        remuxToMuxer(
                            inputFiles = inputs,
                            muxerFactory = {
                                MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                            },
                            totalDurationSec = totalDurationSec,
                            onRemuxProgress = onRemuxProgress
                        )
                        finalSize = pfd.statSize.coerceAtLeast(0L)
                    } ?: throw IOException("MediaStore dosya tanımlayıcısı açılamadı")

                    val doneValues = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(pendingUri, doneValues, null, null)

                    val resolvedSize = if (finalSize > 0L) finalSize else queryUriSize(context, pendingUri)
                    rawVideoFile.delete()
                    rawAudioFile?.delete()
                    onRemuxProgress(100)

                    return HlsExportResult(
                        publicUri = pendingUri,
                        fileName = targetMp4Name,
                        mimeType = "video/mp4",
                        fileSizeBytes = resolvedSize,
                        usedTsFallback = false
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Direct MediaStore MediaMuxer remux failed, falling back to raw stream", e)
                    runCatching { resolver.delete(pendingUri, null, null) }
                }
            }
        } else {
            val mp4Output = File(workDir, "remuxed_output.mp4")
            if (mp4Output.exists()) mp4Output.delete()
            try {
                remuxToMuxer(
                    inputFiles = inputs,
                    muxerFactory = {
                        MediaMuxer(mp4Output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    },
                    totalDurationSec = totalDurationSec,
                    onRemuxProgress = onRemuxProgress
                )
                if (!mp4Output.exists() || mp4Output.length() <= 0L) {
                    throw IOException("Çıktı MP4 dosyası oluşturulamadı")
                }
                val finalSize = mp4Output.length()
                val publicUri = MediaStoreExporter.exportToPublicDownloads(
                    context = context,
                    sourceFile = mp4Output,
                    fileName = targetMp4Name,
                    mimeType = "video/mp4"
                )
                mp4Output.delete()
                rawVideoFile.delete()
                rawAudioFile?.delete()
                onRemuxProgress(100)
                return HlsExportResult(
                    publicUri = publicUri,
                    fileName = targetMp4Name,
                    mimeType = "video/mp4",
                    fileSizeBytes = finalSize,
                    usedTsFallback = false
                )
            } catch (e: Exception) {
                Log.w(TAG, "File MediaMuxer remux failed, falling back to raw stream", e)
                mp4Output.delete()
            }
        }

        // Final safe fallback: never discard downloaded stream
        rawAudioFile?.delete()
        val fallbackExt = if (isFmp4) "mp4" else "ts"
        val fallbackMime = if (isFmp4) "video/mp4" else "video/mp2t"
        val fallbackFileName = "$outputBaseName.$fallbackExt"
        val fallbackSize = rawVideoFile.length()
        val fallbackUri = MediaStoreExporter.exportToPublicDownloads(
            context = context,
            sourceFile = rawVideoFile,
            fileName = fallbackFileName,
            mimeType = fallbackMime
        )
        rawVideoFile.delete()

        return HlsExportResult(
            publicUri = fallbackUri,
            fileName = fallbackFileName,
            mimeType = fallbackMime,
            fileSizeBytes = fallbackSize,
            usedTsFallback = !isFmp4
        )
    }

    /**
     * Remuxes a separate video file + audio file (e.g. YouTube 1080p/2K MP4 + M4A)
     * directly into public Downloads as a single .mp4 (prefers bundled FFmpeg for perfect B-frames,
     * falls back to Android's native MediaMuxer).
     */
    fun muxAdaptiveStreamsDirectlyToDownloads(
        context: Context,
        workDir: File,
        videoFile: File,
        audioFile: File,
        outputBaseName: String,
        onRemuxProgress: (Int) -> Unit = {}
    ): HlsExportResult {
        val targetMp4Name = "$outputBaseName.mp4"

        // Try bundled FFmpeg first (-c copy -movflags +faststart) for flawless B-frame & audio sync across all players
        val ffmpegOutput = File(workDir, "ffmpeg_adaptive.mp4")
        if (tryRemuxWithBundledFFmpeg(
                context = context,
                videoInput = videoFile,
                audioInput = audioFile,
                outputFile = ffmpegOutput,
                useAacAdtsFilter = false,
                totalDurationSec = 0.0,
                onRemuxProgress = onRemuxProgress
            )
        ) {
            val finalSize = ffmpegOutput.length()
            val publicUri = MediaStoreExporter.exportToPublicDownloads(
                context = context,
                sourceFile = ffmpegOutput,
                fileName = targetMp4Name,
                mimeType = "video/mp4"
            )
            ffmpegOutput.delete()
            onRemuxProgress(100)
            return HlsExportResult(
                publicUri = publicUri,
                fileName = targetMp4Name,
                mimeType = "video/mp4",
                fileSizeBytes = finalSize,
                usedTsFallback = false
            )
        }
        ffmpegOutput.delete()

        val inputs = listOf(videoFile, audioFile)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, targetMp4Name)
                put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val pendingUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("MediaStore kaydı oluşturulamadı")

            try {
                val finalSize: Long
                resolver.openFileDescriptor(pendingUri, "rw")?.use { pfd ->
                    remuxToMuxer(
                        inputFiles = inputs,
                        muxerFactory = {
                            MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                        },
                        totalDurationSec = 0.0,
                        onRemuxProgress = onRemuxProgress
                    )
                    finalSize = pfd.statSize.coerceAtLeast(0L)
                } ?: throw IOException("MediaStore FD açılamadı")

                val doneValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(pendingUri, doneValues, null, null)
                val resolvedSize = if (finalSize > 0L) finalSize else queryUriSize(context, pendingUri)
                onRemuxProgress(100)

                return HlsExportResult(
                    publicUri = pendingUri,
                    fileName = targetMp4Name,
                    mimeType = "video/mp4",
                    fileSizeBytes = resolvedSize,
                    usedTsFallback = false
                )
            } catch (e: Exception) {
                runCatching { resolver.delete(pendingUri, null, null) }
                throw e
            }
        } else {
            val mp4Output = File(workDir, "muxed_output.mp4")
            if (mp4Output.exists()) mp4Output.delete()
            try {
                remuxToMuxer(
                    inputFiles = inputs,
                    muxerFactory = {
                        MediaMuxer(mp4Output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    },
                    totalDurationSec = 0.0,
                    onRemuxProgress = onRemuxProgress
                )
                val finalSize = mp4Output.length()
                val publicUri = MediaStoreExporter.exportToPublicDownloads(
                    context = context,
                    sourceFile = mp4Output,
                    fileName = targetMp4Name,
                    mimeType = "video/mp4"
                )
                mp4Output.delete()
                onRemuxProgress(100)
                return HlsExportResult(
                    publicUri = publicUri,
                    fileName = targetMp4Name,
                    mimeType = "video/mp4",
                    fileSizeBytes = finalSize,
                    usedTsFallback = false
                )
            } catch (e: Exception) {
                mp4Output.delete()
                throw e
            }
        }
    }

    private fun tryRemuxWithBundledFFmpeg(
        context: Context,
        videoInput: File,
        audioInput: File?,
        outputFile: File,
        useAacAdtsFilter: Boolean,
        totalDurationSec: Double,
        onRemuxProgress: (Int) -> Unit
    ): Boolean {
        val appContext = context.applicationContext
        runCatching {
            YoutubeDL.getInstance().init(appContext)
            FFmpeg.getInstance().init(appContext)
        }

        val ffmpegBin = File(appContext.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!ffmpegBin.exists()) {
            Log.w(TAG, "libffmpeg.so not found at ${ffmpegBin.absolutePath}")
            return false
        }

        val basePackages = File(appContext.noBackupFilesDir, "youtubedl-android/packages")
        val ldLibraryPath = listOf(
            File(basePackages, "python/usr/lib").absolutePath,
            File(basePackages, "ffmpeg/usr/lib").absolutePath
        ).joinToString(":")

        // Attempt 1: with aac_adtstoasc (for MPEG-TS AAC audio -> clean MP4 AudioSpecificConfig)
        if (useAacAdtsFilter) {
            val ok = runFFmpegProcess(
                ffmpegBin = ffmpegBin,
                ldLibraryPath = ldLibraryPath,
                videoInput = videoInput,
                audioInput = audioInput,
                outputFile = outputFile,
                withAacAdtsFilter = true,
                totalDurationSec = totalDurationSec,
                onRemuxProgress = onRemuxProgress
            )
            if (ok) return true
            Log.w(TAG, "FFmpeg remux with aac_adtstoasc failed, retrying without bitstream filter")
            outputFile.delete()
        }

        // Attempt 2: plain -c copy -movflags +faststart (handles MP3/AC3/Opus audio or fMP4 cleanly)
        return runFFmpegProcess(
            ffmpegBin = ffmpegBin,
            ldLibraryPath = ldLibraryPath,
            videoInput = videoInput,
            audioInput = audioInput,
            outputFile = outputFile,
            withAacAdtsFilter = false,
            totalDurationSec = totalDurationSec,
            onRemuxProgress = onRemuxProgress
        )
    }

    private fun runFFmpegProcess(
        ffmpegBin: File,
        ldLibraryPath: String,
        videoInput: File,
        audioInput: File?,
        outputFile: File,
        withAacAdtsFilter: Boolean,
        totalDurationSec: Double,
        onRemuxProgress: (Int) -> Unit
    ): Boolean {
        if (outputFile.exists()) outputFile.delete()

        val cmd = buildList {
            add(ffmpegBin.absolutePath)
            add("-y")
            add("-hide_banner")
            add("-loglevel")
            add("warning")
            add("-fflags")
            add("+genpts")
            add("-i")
            add(videoInput.absolutePath)
            if (audioInput != null && audioInput.exists()) {
                add("-i")
                add(audioInput.absolutePath)
                add("-map")
                add("0:v:0")
                add("-map")
                add("1:a:0")
            }
            add("-c")
            add("copy")
            if (withAacAdtsFilter) {
                add("-bsf:a")
                add("aac_adtstoasc")
            }
            add("-movflags")
            add("+faststart")
            add("-progress")
            add("pipe:1")
            add("-nostats")
            add(outputFile.absolutePath)
        }

        return try {
            val pb = ProcessBuilder(cmd)
            pb.environment()["LD_LIBRARY_PATH"] = ldLibraryPath
            pb.redirectErrorStream(true)
            val process = pb.start()

            val totalDurationUs = (totalDurationSec * 1_000_000.0).toLong()
            var lastReportedPct = 0
            var lastReportMs = 0L
            val errorLines = StringBuilder()

            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.startsWith("out_time_us=")) {
                        val outUs = line.substringAfter("out_time_us=").trim().toLongOrNull() ?: continue
                        if (totalDurationUs > 0L && outUs > 0L) {
                            val now = System.currentTimeMillis()
                            val pct = ((outUs * 99L) / totalDurationUs).toInt().coerceIn(1, 99)
                            if (pct != lastReportedPct && now - lastReportMs >= 250L) {
                                lastReportedPct = pct
                                lastReportMs = now
                                onRemuxProgress(pct)
                            }
                        }
                    } else if (!line.contains("=")) {
                        if (errorLines.length < 500) errorLines.appendLine(line)
                    }
                }
            }

            val exitCode = process.waitFor()
            if (exitCode == 0 && outputFile.exists() && outputFile.length() > 0L) {
                true
            } else {
                Log.w(TAG, "FFmpeg exited with code $exitCode: $errorLines")
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "FFmpeg process execution failed: ${e.message}")
            false
        }
    }

    private fun queryUriSize(context: Context, uri: Uri): Long {
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                afd.length.coerceAtLeast(0L)
            } ?: 0L
        }.getOrDefault(0L)
    }

    private fun concatenateFiles(files: List<File>, destination: File) {
        val buffer = ByteArray(128 * 1024)
        BufferedOutputStream(FileOutputStream(destination), 128 * 1024).use { out ->
            for (file in files) {
                if (!file.exists() || file.length() == 0L) continue
                FileInputStream(file).use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                    }
                }
            }
            out.flush()
        }
        if (destination.length() <= 0L) {
            throw IOException("Birleştirilen segment dosyası boş")
        }
    }

    private fun remuxToMuxer(
        inputFiles: List<File>,
        muxerFactory: () -> MediaMuxer,
        totalDurationSec: Double,
        onRemuxProgress: (Int) -> Unit
    ) {
        val extractors = mutableListOf<MediaExtractor>()
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            muxer = muxerFactory()

            val extractorTrackMaps = mutableListOf<Pair<MediaExtractor, Map<Int, Int>>>()
            val videoTrackIds = mutableSetOf<Int>()
            var maxBufferSize = DEFAULT_BUFFER_SIZE
            var rotationSet = false
            var estimatedDurationUs = (totalDurationSec * 1_000_000.0).toLong()

            for (inputFile in inputFiles) {
                val extractor = MediaExtractor()
                extractor.setDataSource(inputFile.absolutePath)
                extractors.add(extractor)

                val trackMap = mutableMapOf<Int, Int>()
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (!mime.startsWith("video/") && !mime.startsWith("audio/")) {
                        continue
                    }

                    val addedTrack = runCatching { muxer.addTrack(format) }.getOrNull()
                    if (addedTrack != null) {
                        trackMap[i] = addedTrack
                        if (mime.startsWith("video/")) videoTrackIds.add(addedTrack)
                        extractor.selectTrack(i)
                        if (estimatedDurationUs <= 0L && format.containsKey(MediaFormat.KEY_DURATION)) {
                            estimatedDurationUs = runCatching {
                                format.getLong(MediaFormat.KEY_DURATION)
                            }.getOrDefault(0L)
                        }
                        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                            val trackMax = runCatching {
                                format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                            }.getOrDefault(0)
                            if (trackMax > maxBufferSize) {
                                maxBufferSize = trackMax
                            }
                        }
                        if (!rotationSet && mime.startsWith("video/") && format.containsKey(MediaFormat.KEY_ROTATION)) {
                            val rotation = runCatching {
                                format.getInteger(MediaFormat.KEY_ROTATION)
                            }.getOrDefault(0)
                            muxer.setOrientationHint(rotation)
                            rotationSet = true
                        }
                    }
                }
                if (trackMap.isNotEmpty()) {
                    extractorTrackMaps.add(extractor to trackMap)
                }
            }

            if (extractorTrackMaps.isEmpty()) {
                throw IOException("MediaMuxer ile uyumlu video/ses izi bulunamadı")
            }

            muxer.start()
            muxerStarted = true
            onRemuxProgress(1)

            val byteBuffer = ByteBuffer.allocate(maxBufferSize)
            val bufferInfo = MediaCodec.BufferInfo()
            var totalSamplesWritten = 0L
            var lastProgressReportMs = System.currentTimeMillis()
            var lastReportedPercent = 1

            for ((extractorIdx, pair) in extractorTrackMaps.withIndex()) {
                val (extractor, trackMap) = pair
                val lastAudioPtsByTrack = mutableMapOf<Int, Long>()
                val basePtsByTrack = mutableMapOf<Int, Long>()

                while (true) {
                    byteBuffer.clear()
                    val sampleSize = extractor.readSampleData(byteBuffer, 0)
                    if (sampleSize < 0) break

                    val sourceTrack = extractor.sampleTrackIndex
                    val muxerTrack = trackMap[sourceTrack]
                    if (muxerTrack != null) {
                        val rawPts = extractor.sampleTime
                        if (rawPts >= 0L) {
                            val basePts = basePtsByTrack.getOrPut(muxerTrack) { rawPts }
                            var normalizedPts = (rawPts - basePts).coerceAtLeast(0L)
                            // Only enforce strict monotonic PTS on audio tracks; preserve B-frame PTS order on video tracks!
                            if (muxerTrack !in videoTrackIds) {
                                val prevPts = lastAudioPtsByTrack[muxerTrack]
                                if (prevPts != null && normalizedPts <= prevPts) {
                                    normalizedPts = prevPts + 1L
                                }
                                lastAudioPtsByTrack[muxerTrack] = normalizedPts
                            }

                            bufferInfo.offset = 0
                            bufferInfo.size = sampleSize
                            bufferInfo.presentationTimeUs = normalizedPts
                            bufferInfo.flags = mapSampleFlags(extractor.sampleFlags)

                            muxer.writeSampleData(muxerTrack, byteBuffer, bufferInfo)
                            totalSamplesWritten++

                            if (extractorIdx == 0 && estimatedDurationUs > 0L) {
                                val now = System.currentTimeMillis()
                                if (now - lastProgressReportMs >= 250L) {
                                    val pct = ((normalizedPts * 99L) / estimatedDurationUs).toInt().coerceIn(1, 99)
                                    if (pct != lastReportedPercent) {
                                        lastReportedPercent = pct
                                        onRemuxProgress(pct)
                                    }
                                    lastProgressReportMs = now
                                }
                            }
                        }
                    }
                    extractor.advance()
                }
            }

            if (totalSamplesWritten == 0L) {
                throw IOException("MediaMuxer hiç medya örneği yazamadı")
            }
        } finally {
            for (extractor in extractors) {
                runCatching { extractor.release() }
            }
            if (muxer != null) {
                if (muxerStarted) {
                    runCatching { muxer.stop() }
                }
                runCatching { muxer.release() }
            }
        }
    }

    private fun mapSampleFlags(extractorFlags: Int): Int {
        var codecFlags = 0
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((extractorFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return codecFlags
    }
}

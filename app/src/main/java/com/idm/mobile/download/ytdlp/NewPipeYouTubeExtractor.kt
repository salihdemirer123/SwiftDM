package com.idm.mobile.download.ytdlp

import android.util.Log
import com.idm.mobile.download.DownloadFormatting
import com.idm.mobile.ui.i18n.LanguageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.IOException
import java.util.concurrent.TimeUnit

private class OkHttpNewPipeDownloader(
    private val client: OkHttpClient
) : Downloader() {

    override fun execute(request: Request): Response {
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()

        val requestBody = when {
            dataToSend != null -> dataToSend.toRequestBody(null)
            httpMethod.equals("POST", ignoreCase = true) ||
                httpMethod.equals("PUT", ignoreCase = true) -> ByteArray(0).toRequestBody("".toMediaTypeOrNull())
            else -> null
        }

        val okBuilder = okhttp3.Request.Builder()
            .method(httpMethod, requestBody)
            .url(url)
            .header("User-Agent", USER_AGENT)

        for ((headerName, headerValueList) in headers) {
            if (headerValueList.size > 1) {
                okBuilder.removeHeader(headerName)
                for (value in headerValueList) {
                    okBuilder.addHeader(headerName, value)
                }
            } else if (headerValueList.size == 1) {
                okBuilder.header(headerName, headerValueList[0])
            }
        }

        client.newCall(okBuilder.build()).execute().use { response ->
            if (response.code == 429) {
                throw ReCaptchaException("reCaptcha Challenge requested", url)
            }
            val bodyString = response.body?.string().orEmpty()
            val latestUrl = response.request.url.toString()
            return Response(
                response.code,
                response.message,
                response.headers.toMultimap(),
                bodyString,
                latestUrl
            )
        }
    }

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    }
}

object NewPipeYouTubeExtractor {

    private const val TAG = "NewPipeYouTube"
    @Volatile
    private var initialized = false

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private fun ensureInitialized() {
        if (initialized) return
        synchronized(this) {
            if (!initialized) {
                NewPipe.init(OkHttpNewPipeDownloader(okHttpClient))
                initialized = true
                Log.i(TAG, "NewPipeExtractor initialized")
            }
        }
    }

    suspend fun extractYouTubeInfo(url: String): YtDlpVideoResult = withContext(Dispatchers.IO) {
        ensureInitialized()
        val startMs = System.currentTimeMillis()
        val info = StreamInfo.getInfo(ServiceList.YouTube, url)

        val title = info.name?.trim().orEmpty().ifBlank { "YouTube Video" }
        val uploader = info.uploaderName?.trim().orEmpty()
        val durationSec = info.duration.coerceAtLeast(0L)

        // Pick best M4A audio stream for native MediaMuxer MP4 compatibility
        val bestAudio = selectBestAudioStream(info.audioStreams.orEmpty())
        val bestAudioUrl = bestAudio?.content.orEmpty()
        val bestAudioBytes = estimateAudioBytes(bestAudio, durationSec)

        val videoOnlyStreams = info.videoOnlyStreams.orEmpty()
            .filter { !it.content.isNullOrBlank() && it.height > 0 }
        val muxedStreams = info.videoStreams.orEmpty()
            .filter { !it.content.isNullOrBlank() && it.height > 0 }

        val options = buildYouTubeOptions(
            videoOnlyStreams = videoOnlyStreams,
            muxedStreams = muxedStreams,
            bestAudioUrl = bestAudioUrl,
            bestAudioBytes = bestAudioBytes,
            durationSec = durationSec
        )

        if (options.none { !it.isAudioOnly }) {
            throw IOException("NewPipeExtractor video akışı döndürmedi")
        }

        val elapsed = System.currentTimeMillis() - startMs
        Log.i(
            TAG,
            "NewPipe YouTube extraction succeeded in ${elapsed}ms for $url " +
                "(${options.size} options, maxHeight=${(videoOnlyStreams + muxedStreams).maxOfOrNull { it.height }})"
        )

        YtDlpVideoResult(
            sourceUrl = url,
            title = title,
            uploader = uploader,
            durationSec = durationSec,
            options = options
        )
    }

    private fun selectBestAudioStream(audioStreams: List<AudioStream>): AudioStream? {
        val valid = audioStreams.filter { !it.content.isNullOrBlank() }
        if (valid.isEmpty()) return null
        val m4a = valid.filter { it.format == MediaFormat.M4A }
        val candidates = if (m4a.isNotEmpty()) m4a else valid
        return candidates.maxByOrNull { it.averageBitrate }
    }

    private fun buildYouTubeOptions(
        videoOnlyStreams: List<VideoStream>,
        muxedStreams: List<VideoStream>,
        bestAudioUrl: String,
        bestAudioBytes: Long,
        durationSec: Long
    ): List<YtDlpFormatOption> {
        val options = mutableListOf<YtDlpFormatOption>()
        val standardHeights = listOf(2160, 1440, 1080, 720, 480, 360, 240, 144)

        val allStreams = videoOnlyStreams + muxedStreams
        val distinctHeights = allStreams.map { it.height }.distinct().sortedDescending()

        val heightBuckets = linkedMapOf<Int, Int>()
        for (h in distinctHeights) {
            val nearest = standardHeights.firstOrNull { kotlin.math.abs(it - h) <= 30 } ?: h
            if (!heightBuckets.containsKey(nearest)) {
                heightBuckets[nearest] = h
            }
        }

        for ((displayHeight, actualHeight) in heightBuckets.entries.sortedByDescending { it.key }.take(7)) {
            val matchingMuxed = muxedStreams
                .filter { it.height == actualHeight && it.format == MediaFormat.MPEG_4 }
                .maxByOrNull { it.bitrate }

            val matchingAdaptiveMp4 = videoOnlyStreams
                .filter { it.height == actualHeight && it.format == MediaFormat.MPEG_4 }
                .sortedWith(
                    // Prefer H.264 (avc1) over AV1 for maximum hardware MediaMuxer + player compatibility
                    compareByDescending<VideoStream> { it.codec?.startsWith("avc1", ignoreCase = true) == true }
                        .thenByDescending { it.bitrate }
                )
                .firstOrNull()

            val matchingAdaptiveAny = videoOnlyStreams
                .filter { it.height == actualHeight }
                .maxByOrNull { it.bitrate }

            // Prefer progressive MP4 for <=360p; prefer adaptive MP4 (H.264/AV1 + M4A) for higher qualities
            val chosenMuxed = if (actualHeight <= 360) matchingMuxed else null
            val chosenAdaptive = if (chosenMuxed == null) (matchingAdaptiveMp4 ?: matchingAdaptiveAny) else null
            val fallbackMuxed = if (chosenMuxed == null && chosenAdaptive == null) matchingMuxed else null

            val label = when {
                displayHeight >= 2160 -> "4K (2160p) MP4"
                displayHeight >= 1440 -> "2K (1440p) MP4"
                else -> "${displayHeight}p MP4"
            }

            if (chosenMuxed != null || fallbackMuxed != null) {
                val stream = (chosenMuxed ?: fallbackMuxed)!!
                val estBytes = estimateVideoBytes(stream, durationSec)
                options.add(
                    YtDlpFormatOption(
                        id = "np_video_$actualHeight",
                        formatSelector = YtDlpManager.buildVideoFormatSelector(actualHeight),
                        label = label,
                        sizeLabel = if (estBytes > 0L) "~${DownloadFormatting.formatBytes(estBytes)}" else "",
                        isAudioOnly = false,
                        audioFormat = "",
                        extension = "mp4",
                        estimatedBytes = estBytes,
                        directUrl = stream.content.orEmpty(),
                        directAudioUrl = ""
                    )
                )
            } else if (chosenAdaptive != null && bestAudioUrl.isNotBlank()) {
                val videoBytes = estimateVideoBytes(chosenAdaptive, durationSec)
                val totalBytes = when {
                    videoBytes > 0L && bestAudioBytes > 0L -> videoBytes + bestAudioBytes
                    videoBytes > 0L -> videoBytes
                    else -> -1L
                }
                // Only use native MediaMuxer fast-path when video is MPEG_4 container (H.264/AV1 MP4 + M4A);
                // WebM/VP9 streams (like some 2K/4K) still list fast & can use MediaMuxer or yt-dlp fallback
                val isNativeMp4Compatible = chosenAdaptive.format == MediaFormat.MPEG_4
                options.add(
                    YtDlpFormatOption(
                        id = "np_video_$actualHeight",
                        formatSelector = YtDlpManager.buildVideoFormatSelector(actualHeight),
                        label = label,
                        sizeLabel = if (totalBytes > 0L) "~${DownloadFormatting.formatBytes(totalBytes)}" else "",
                        isAudioOnly = false,
                        audioFormat = "",
                        extension = "mp4",
                        estimatedBytes = totalBytes,
                        directUrl = if (isNativeMp4Compatible) chosenAdaptive.content.orEmpty() else "",
                        directAudioUrl = if (isNativeMp4Compatible) bestAudioUrl else ""
                    )
                )
            }
        }

        val s = LanguageManager.strings()
        val audioSizeText = if (bestAudioBytes > 0L) "~${DownloadFormatting.formatBytes(bestAudioBytes)}" else ""
        options.add(
            YtDlpFormatOption(
                id = "np_audio_m4a",
                formatSelector = "bestaudio[ext=m4a]/bestaudio/best",
                label = s.audioOnlyM4a,
                sizeLabel = audioSizeText,
                isAudioOnly = true,
                audioFormat = "m4a",
                extension = "m4a",
                estimatedBytes = bestAudioBytes,
                directUrl = bestAudioUrl,
                directAudioUrl = ""
            )
        )
        options.add(
            YtDlpFormatOption(
                id = "np_audio_mp3",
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

    private fun estimateVideoBytes(stream: VideoStream, durationSec: Long): Long {
        val exact = stream.itagItem?.contentLength ?: -1L
        if (exact > 0L) return exact
        if (stream.bitrate > 0 && durationSec > 0L) {
            return (stream.bitrate.toLong() * durationSec) / 8L
        }
        return -1L
    }

    private fun estimateAudioBytes(stream: AudioStream?, durationSec: Long): Long {
        if (stream == null) return -1L
        val exact = stream.itagItem?.contentLength ?: -1L
        if (exact > 0L) return exact
        val bps = when {
            stream.bitrate > 0 -> stream.bitrate.toLong()
            stream.averageBitrate > 0 -> stream.averageBitrate.toLong() * 1000L
            else -> 0L
        }
        if (bps > 0L && durationSec > 0L) {
            return (bps * durationSec) / 8L
        }
        return -1L
    }
}

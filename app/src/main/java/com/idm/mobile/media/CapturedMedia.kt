package com.idm.mobile.media

import android.net.Uri
import com.idm.mobile.download.hls.HlsVariant
import com.idm.mobile.ui.i18n.AppStrings
import java.util.Locale

data class CapturedMedia(
    val url: String,
    val contentType: String,
    val contentLength: Long,
    val cookie: String,
    val userAgent: String,
    val referer: String,
    val pageUrl: String,
    val detectedAt: Long,
    val hlsVariants: List<HlsVariant> = emptyList(),
    val hlsDurationSec: Double = 0.0,
    val hlsSegmentCount: Int = 0
) {
    val normalizedKey: String
        get() = url.substringBefore('#')

    val isHlsStream: Boolean
        get() {
            val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
            val mime = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
            return path.endsWith(".m3u8") || mime.contains("mpegurl")
        }

    val isDashStream: Boolean
        get() {
            val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
            val mime = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
            return path.endsWith(".mpd") || mime.contains("dash+xml")
        }

    val isAdaptiveStream: Boolean
        get() = isHlsStream || isDashStream

    val formatLabel: String
        get() {
            val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
            val mime = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
            return when {
                path.endsWith(".m3u8") || mime.contains("mpegurl") -> "HLS / M3U8"
                path.endsWith(".mpd") || mime.contains("dash+xml") -> "DASH / MPD"
                path.endsWith(".mp4") || mime == "video/mp4" -> "MP4"
                path.endsWith(".webm") || mime == "video/webm" -> "WEBM"
                mime.startsWith("video/") -> mime.removePrefix("video/").uppercase(Locale.ROOT)
                else -> "VIDEO"
            }
        }

    val displayName: String
        get() {
            val lastSegment = try {
                Uri.parse(url).lastPathSegment
            } catch (_: Exception) {
                null
            }
            if (!lastSegment.isNullOrBlank() && lastSegment.length <= 80) {
                return lastSegment
            }
            val host = try {
                Uri.parse(url).host.orEmpty()
            } catch (_: Exception) {
                ""
            }
            return if (host.isNotBlank()) "$host ($formatLabel)" else "Yakalanan Medya ($formatLabel)"
        }

    fun formattedSize(strings: AppStrings): String = when {
        hlsVariants.isNotEmpty() -> {
            val topQuality = hlsVariants.first().qualityLabel
            strings.hlsQualitiesSummary(hlsVariants.size, topQuality)
        }
        isHlsStream && hlsSegmentCount > 0 -> {
            val durText = if (hlsDurationSec >= 1.0) "${formatDuration(hlsDurationSec)} • " else ""
            "$durText${strings.hlsSegmentsCount(hlsSegmentCount)}"
        }
        isHlsStream -> strings.hlsVideoStream
        isDashStream -> strings.dashStream
        contentLength > 0 -> formatBytes(contentLength)
        else -> strings.sizeUnknown
    }

    val formattedSize: String
        get() = when {
            hlsVariants.isNotEmpty() -> {
                val topQuality = hlsVariants.first().qualityLabel
                "${hlsVariants.size} kalite • Maks $topQuality"
            }
            isHlsStream && hlsSegmentCount > 0 -> {
                val durText = if (hlsDurationSec >= 1.0) "${formatDuration(hlsDurationSec)} • " else ""
                "$durText$hlsSegmentCount parça"
            }
            isHlsStream -> "HLS Video Akışı"
            isDashStream -> "DASH Akışı"
            contentLength > 0 -> formatBytes(contentLength)
            else -> "Boyut bilinmiyor"
        }

    companion object {
        private fun formatBytes(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
            val mb = kb / 1024.0
            if (mb < 1024) return String.format(Locale.US, "%.2f MB", mb)
            val gb = mb / 1024.0
            return String.format(Locale.US, "%.2f GB", gb)
        }

        private fun formatDuration(seconds: Double): String {
            val totalSec = seconds.toLong().coerceAtLeast(0L)
            val h = totalSec / 3600L
            val m = (totalSec % 3600L) / 60L
            val s = totalSec % 60L
            return if (h > 0) {
                String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.US, "%d:%02d", m, s)
            }
        }
    }
}

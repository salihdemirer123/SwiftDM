package com.idm.mobile.download.hls

import com.idm.mobile.download.DownloadFormatting
import java.util.Locale

data class HlsKey(
    val method: String,
    val uri: String?,
    val ivHex: String?
)

data class HlsSegment(
    val index: Int,
    val sequenceNumber: Long,
    val url: String,
    val durationSec: Double,
    val key: HlsKey?,
    val mapUri: String?
)

data class HlsVariant(
    val url: String,
    val bandwidth: Long,
    val width: Int?,
    val height: Int?,
    val codecs: String,
    val name: String,
    val audioUrl: String? = null,
    val estimatedTotalBytes: Long = -1L
) {
    val qualityLabel: String
        get() = when {
            height != null && height > 0 -> "${height}p"
            name.isNotBlank() -> if (name.all { it.isDigit() }) "${name}p" else name
            bandwidth > 0 -> "${bandwidth / 1000} kbps"
            else -> "Standart"
        }

    val detailLabel: String
        get() = when {
            estimatedTotalBytes > 0L -> "~${DownloadFormatting.formatBytes(estimatedTotalBytes)}"
            bandwidth > 0L -> {
                val mbPerMin = (bandwidth / 8.0 * 60.0) / (1024.0 * 1024.0)
                if (mbPerMin >= 10.0) {
                    String.format(Locale.US, "~%.0f MB/dk", mbPerMin)
                } else {
                    String.format(Locale.US, "~%.1f MB/dk", mbPerMin)
                }
            }
            else -> ""
        }
}

sealed class HlsPlaylist {
    data class MasterPlaylist(
        val baseUrl: String,
        val variants: List<HlsVariant>
    ) : HlsPlaylist()

    data class MediaPlaylist(
        val baseUrl: String,
        val mediaSequence: Long,
        val mapUri: String?,
        val segments: List<HlsSegment>,
        val totalDurationSec: Double,
        val isFmp4: Boolean
    ) : HlsPlaylist()
}

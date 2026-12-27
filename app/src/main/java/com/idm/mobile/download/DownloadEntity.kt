package com.idm.mobile.download

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val fileName: String,
    val url: String,
    val mimeType: String,
    val cookie: String,
    val userAgent: String,
    val referer: String,
    val totalBytes: Long,
    val downloadedBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val threadCount: Int = 1,
    val supportsRange: Boolean = false,
    val status: String = DownloadStatus.QUEUED.name,
    val tempFilePath: String = "",
    val publicUri: String = "",
    val chunksState: String = "",
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val downloadType: String = TYPE_DIRECT,
    val audioUrl: String = "",
    val totalSegments: Int = 0,
    val downloadedSegments: Int = 0,
    val phaseLabel: String = "",
    val ytdlpFormat: String = "",
    val ytdlpAudioFormat: String = ""
) {
    val isHls: Boolean
        get() = downloadType == TYPE_HLS

    val isYtDlp: Boolean
        get() = downloadType == TYPE_YTDLP

    val isAdaptiveMux: Boolean
        get() = downloadType == TYPE_ADAPTIVE_MUX

    val downloadStatus: DownloadStatus
        get() = DownloadStatus.fromString(status)

    val progressFraction: Float
        get() = when {
            isHls && totalSegments > 0 ->
                (downloadedSegments.toFloat() / totalSegments.toFloat()).coerceIn(0f, 1f)
            (isYtDlp || isAdaptiveMux) && totalSegments == 100 ->
                (downloadedSegments.toFloat() / 100f).coerceIn(0f, 1f)
            totalBytes > 0L ->
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }

    val progressPercent: Int
        get() = when {
            isHls && totalSegments > 0 ->
                ((downloadedSegments * 100) / totalSegments).coerceIn(0, 100)
            (isYtDlp || isAdaptiveMux) && totalSegments == 100 ->
                downloadedSegments.coerceIn(0, 100)
            totalBytes > 0L ->
                ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
            else -> -1
        }

    companion object {
        const val TYPE_DIRECT = "DIRECT"
        const val TYPE_HLS = "HLS"
        const val TYPE_YTDLP = "YTDLP"
        const val TYPE_ADAPTIVE_MUX = "ADAPTIVE_MUX"
    }
}

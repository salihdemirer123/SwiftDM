package com.idm.mobile.download

import java.util.Locale

object DownloadFormatting {

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "Bilinmiyor"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 KB/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun sanitizeFileName(rawName: String, mimeType: String): String {
        val cleaned = rawName
            .substringBefore('?')
            .substringBefore('#')
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            .trim()
            .ifBlank { "video_${System.currentTimeMillis()}" }

        val hasExtension = cleaned.contains('.') && cleaned.substringAfterLast('.').length in 2..5
        if (hasExtension) return cleaned

        val ext = when {
            mimeType.contains("mp4", ignoreCase = true) -> "mp4"
            mimeType.contains("webm", ignoreCase = true) -> "webm"
            mimeType.contains("matroska", ignoreCase = true) -> "mkv"
            mimeType.contains("quicktime", ignoreCase = true) -> "mov"
            else -> "mp4"
        }
        return "$cleaned.$ext"
    }
}

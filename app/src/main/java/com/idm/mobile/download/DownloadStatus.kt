package com.idm.mobile.download

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED;

    companion object {
        fun fromString(value: String): DownloadStatus =
            entries.firstOrNull { it.name == value } ?: FAILED
    }
}

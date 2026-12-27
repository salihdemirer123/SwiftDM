package com.idm.mobile.download

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun getById(id: Long): DownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: DownloadEntity): Long

    @Update
    suspend fun update(entity: DownloadEntity)

    @Query(
        """
        UPDATE downloads
        SET downloadedBytes = :downloadedBytes,
            speedBytesPerSec = :speedBytesPerSec,
            chunksState = :chunksState,
            updatedAt = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateProgress(
        id: Long,
        downloadedBytes: Long,
        speedBytesPerSec: Long,
        chunksState: String,
        updatedAt: Long
    )

    @Query(
        """
        UPDATE downloads
        SET downloadedSegments = :downloadedSegments,
            totalSegments = :totalSegments,
            downloadedBytes = :downloadedBytes,
            speedBytesPerSec = :speedBytesPerSec,
            threadCount = :threadCount,
            phaseLabel = :phaseLabel,
            updatedAt = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateHlsProgress(
        id: Long,
        downloadedSegments: Int,
        totalSegments: Int,
        downloadedBytes: Long,
        speedBytesPerSec: Long,
        threadCount: Int,
        phaseLabel: String,
        updatedAt: Long
    )

    @Query(
        """
        UPDATE downloads
        SET downloadedSegments = :percent,
            totalSegments = 100,
            downloadedBytes = :downloadedBytes,
            totalBytes = CASE WHEN :totalBytes > 0 THEN :totalBytes ELSE totalBytes END,
            speedBytesPerSec = :speedBytesPerSec,
            phaseLabel = :phaseLabel,
            updatedAt = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateYtDlpProgress(
        id: Long,
        percent: Int,
        downloadedBytes: Long,
        totalBytes: Long,
        speedBytesPerSec: Long,
        phaseLabel: String,
        updatedAt: Long
    )

    @Query(
        """
        UPDATE downloads
        SET status = :status,
            errorMessage = :errorMessage,
            speedBytesPerSec = :speedBytesPerSec,
            phaseLabel = :phaseLabel,
            updatedAt = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateStatus(
        id: Long,
        status: String,
        errorMessage: String?,
        speedBytesPerSec: Long,
        phaseLabel: String = "",
        updatedAt: Long
    )

    @Query("UPDATE downloads SET fileName = :fileName, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateFileName(id: Long, fileName: String, updatedAt: Long)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: Long)
}

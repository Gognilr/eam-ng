package com.plant.eam.app.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface OperationDao {
    @Insert
    fun insert(operation: OperationEntity): Long

    @Query("SELECT * FROM op_queue WHERE ownerKey = :owner AND status IN ('PENDING', 'SENDING', 'RETRY') ORDER BY seq ASC LIMIT :limit")
    fun pending(
        owner: String,
        limit: Int,
    ): List<OperationEntity>

    @Query("SELECT * FROM op_queue WHERE ownerKey = :owner AND opId = :opId LIMIT 1")
    fun find(
        owner: String,
        opId: String,
    ): OperationEntity?

    @Query("DELETE FROM op_queue WHERE ownerKey = :owner AND opId = :opId AND status = :expected")
    fun deleteIfStatus(
        owner: String,
        opId: String,
        expected: String,
    ): Int

    @Query(
        "UPDATE op_queue SET status = :status, lastError = :lastError WHERE ownerKey = :owner AND opId = :opId AND status = :expected",
    )
    fun updateIfStatus(
        owner: String,
        opId: String,
        expected: String,
        status: String,
        lastError: String?,
    ): Int

    @Query("SELECT COUNT(*) FROM op_queue WHERE ownerKey = :owner AND status IN ('PENDING', 'SENDING', 'RETRY')")
    fun pendingCount(owner: String): Int

    @Query("SELECT COUNT(*) FROM op_queue WHERE ownerKey = :owner AND status IN ('REJECTED', 'UNVERIFIED', 'PENDING_REVIEW')")
    fun conflictCount(owner: String): Int
}

@Dao
interface FileUploadDao {
    @Insert
    fun insert(file: FileUploadEntity)

    @Query("SELECT * FROM file_queue WHERE ownerKey = :owner AND fileId = :fileId LIMIT 1")
    fun get(
        owner: String,
        fileId: String,
    ): FileUploadEntity?

    @Query("SELECT * FROM file_queue WHERE ownerKey = :owner AND status != 'UPLOADED' ORDER BY fileId ASC")
    fun pending(owner: String): List<FileUploadEntity>

    @Query(
        "UPDATE file_queue SET nextOffset = :nextOffset WHERE ownerKey = :owner AND fileId = :fileId AND (nextOffset + 1048576 = :nextOffset OR sizeBytes = :nextOffset)",
    )
    fun advance(
        owner: String,
        fileId: String,
        nextOffset: Long,
    ): Int

    @Query("UPDATE file_queue SET status = 'UPLOADED', uploadedAt = :at WHERE ownerKey = :owner AND fileId = :fileId")
    fun markUploaded(
        owner: String,
        fileId: String,
        at: java.time.Instant,
    ): Int

    @Query("DELETE FROM file_queue WHERE ownerKey = :owner AND fileId = :fileId")
    fun delete(
        owner: String,
        fileId: String,
    )

    @Query("SELECT COUNT(*) FROM file_queue WHERE ownerKey = :owner AND status != 'UPLOADED'")
    fun pendingCount(owner: String): Int
}

@Dao
abstract class DatasetDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract fun upsertRows(rows: List<DatasetRowEntity>)

    @Query("DELETE FROM dataset_row WHERE datasetCode = :datasetCode AND entityId IN (:entityIds)")
    abstract fun deleteRows(
        datasetCode: String,
        entityIds: List<String>,
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract fun saveCursor(cursor: DatasetCursorEntity)

    @Query("SELECT * FROM dataset_cursor WHERE datasetCode = :datasetCode")
    abstract fun cursor(datasetCode: String): DatasetCursorEntity?

    @Query("SELECT datasetCode, cursor FROM dataset_cursor WHERE cursor IS NOT NULL ORDER BY datasetCode")
    abstract fun incrementalCursors(): List<DatasetIncrementalCursorRow>

    @Query("SELECT datasetCode FROM dataset_cursor WHERE cursor IS NULL ORDER BY datasetCode")
    abstract fun windowedDatasetCodes(): List<String>

    @Query("SELECT * FROM dataset_row WHERE datasetCode = :datasetCode ORDER BY entityId")
    abstract fun rows(datasetCode: String): List<DatasetRowEntity>

    @Query("SELECT entityId, version FROM dataset_row WHERE datasetCode = :datasetCode ORDER BY entityId")
    abstract fun versions(datasetCode: String): List<DatasetVersionRow>

    @Transaction
    open fun applyPage(
        datasetCode: String,
        rows: List<DatasetRowEntity>,
        deletedIds: List<String>,
        nextCursor: Long?,
    ) {
        if (rows.isNotEmpty()) upsertRows(rows)
        if (deletedIds.isNotEmpty()) deleteRows(datasetCode, deletedIds)
        saveCursor(DatasetCursorEntity(datasetCode, nextCursor))
    }
}

data class DatasetVersionRow(
    val entityId: String,
    val version: Long,
)

data class DatasetIncrementalCursorRow(
    val datasetCode: String,
    val cursor: Long,
)

@Dao
abstract class CredentialDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract fun replace(credentials: List<OfflineCredentialEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract fun saveSnapshot(snapshot: CredentialSnapshotEntity)

    @Query("DELETE FROM offline_credential")
    abstract fun clearCredentials()

    @Query("SELECT * FROM offline_credential")
    abstract fun credentials(): List<OfflineCredentialEntity>

    @Query("SELECT * FROM credential_snapshot WHERE id = 1")
    abstract fun snapshot(): CredentialSnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract fun upsertAttempt(attempt: LoginAttemptEntity)

    @Query("SELECT * FROM offline_login_attempt WHERE userId = :userId")
    abstract fun attempt(userId: String): LoginAttemptEntity?

    @Query("DELETE FROM offline_login_attempt WHERE userId = :userId")
    abstract fun clearAttempt(userId: String)

    @Transaction
    open fun replaceSnapshot(
        snapshot: CredentialSnapshotEntity,
        credentials: List<OfflineCredentialEntity>,
    ) {
        clearCredentials()
        replace(credentials)
        saveSnapshot(snapshot)
    }
}

@Dao
interface NotificationDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun persist(notification: NotificationEntity): Long

    @Query("SELECT * FROM notification_inbox WHERE messageId = :messageId AND recipientUserId = :recipientUserId LIMIT 1")
    fun get(
        messageId: String,
        recipientUserId: String,
    ): NotificationEntity?

    @Query("SELECT * FROM notification_inbox WHERE recipientUserId = :recipientUserId ORDER BY sequence DESC")
    fun forUser(recipientUserId: String): List<NotificationEntity>

    @Query("UPDATE notification_inbox SET acknowledged = 1 WHERE sequence = :sequence")
    fun markAcknowledged(sequence: Long)

    @Query("SELECT COUNT(*) FROM notification_inbox WHERE recipientUserId = :recipientUserId AND acknowledged = 0")
    fun pendingCount(recipientUserId: String): Int
}

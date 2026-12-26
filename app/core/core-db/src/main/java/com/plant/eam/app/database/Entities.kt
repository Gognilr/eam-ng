package com.plant.eam.app.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant

@Entity(tableName = "op_queue", indices = [Index(value = ["opId"], unique = true)])
data class OperationEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val opId: String,
    val opType: String,
    val entityId: String,
    val payload: String,
    val fileIdsJson: String,
    val deviceTime: Instant,
    val status: String,
    val lastError: String?,
    val attempts: Int = 0,
    val ownerKey: String? = null,
)

@Entity(tableName = "file_queue")
data class FileUploadEntity(
    @PrimaryKey val fileId: String,
    val localPath: String,
    val sha256: String,
    val sizeBytes: Long,
    val category: String,
    val nextOffset: Long = 0,
    val ownerKey: String? = null,
    val uploadedAt: Instant? = null,
    val status: String = "PENDING",
)

@Entity(tableName = "dataset_row", primaryKeys = ["datasetCode", "entityId"])
data class DatasetRowEntity(
    val datasetCode: String,
    val entityId: String,
    val version: Long,
    val syncSeq: Long?,
    val rowJson: String,
    val localUpdatedAt: Instant,
    val pendingOps: Boolean = false,
)

@Entity(tableName = "dataset_cursor")
data class DatasetCursorEntity(
    @PrimaryKey val datasetCode: String,
    val cursor: Long?,
)

@Entity(tableName = "offline_credential")
data class OfflineCredentialEntity(
    @PrimaryKey val userId: String,
    val displayName: String?,
    val empNo: String?,
    val qrHash: String?,
    val cardHash: String?,
    val cardSalt: String?,
    val pinHash: String,
    val expiresAt: Instant,
    val synchronizedAt: Instant,
)

@Entity(tableName = "credential_snapshot")
data class CredentialSnapshotEntity(
    @PrimaryKey val id: Int = 1,
    val synchronizedAt: Instant,
    val validUntil: Instant?,
    val sharedSessionIdleSeconds: Long?,
)

@Entity(tableName = "offline_login_attempt")
data class LoginAttemptEntity(
    @PrimaryKey val userId: String,
    val failures: Int,
    val lockedUntil: Instant?,
)

@Entity(tableName = "notification_inbox", indices = [Index(value = ["messageId", "recipientUserId"], unique = true)])
data class NotificationEntity(
    @PrimaryKey(autoGenerate = true) val sequence: Long = 0,
    val messageId: String? = null,
    val recipientUserId: String? = null,
    val content: String,
    val receivedAt: Instant,
    val acknowledged: Boolean = false,
)

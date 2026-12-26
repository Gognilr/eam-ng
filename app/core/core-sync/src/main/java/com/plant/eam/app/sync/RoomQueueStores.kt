package com.plant.eam.app.sync

import com.plant.eam.app.database.CredentialDao
import com.plant.eam.app.database.CredentialSnapshotEntity
import com.plant.eam.app.database.DatasetDao
import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.database.FileUploadDao
import com.plant.eam.app.database.ListStringCodec
import com.plant.eam.app.database.NotificationDao
import com.plant.eam.app.database.NotificationEntity
import com.plant.eam.app.database.OperationDao
import com.plant.eam.app.database.OperationEntity
import com.plant.eam.app.security.OfflineCredential
import com.plant.eam.app.security.OfflineCredentialSnapshot
import java.time.Clock
import java.util.UUID

class RoomOperationQueueStore(
    private val dao: OperationDao,
    private val owner: String,
) : OperationQueueStore {
    override fun append(operation: QueuedOperation): QueuedOperation {
        val sequence = dao.insert(operation.toEntity(owner))
        return operation.copy(seq = sequence)
    }

    override fun listPending(limit: Int): List<QueuedOperation> = dao.pending(owner, limit).map(OperationEntity::toQueuedOperation)

    override fun find(opId: UUID): QueuedOperation? = dao.find(owner, opId.toString())?.toQueuedOperation()

    override fun transition(
        current: QueuedOperation,
        next: QueuedOperation?,
    ): Boolean {
        val id = current.opId.toString()
        return if (next == null) {
            dao.deleteIfStatus(owner, id, current.status) == 1
        } else {
            dao.updateIfStatus(owner, id, current.status, next.status, next.lastError) == 1
        }
    }

    override fun pendingCount(): Int = dao.pendingCount(owner)

    fun conflictCount(): Int = dao.conflictCount(owner)
}

class RoomFileUploadProgressStore(
    private val dao: FileUploadDao,
    private val owner: String,
) : FileUploadProgressStore {
    override fun nextOffset(fileId: UUID): Long = requireNotNull(dao.get(owner, fileId.toString())).nextOffset

    override fun recordAcknowledged(
        fileId: UUID,
        nextOffset: Long,
    ) {
        check(dao.advance(owner, fileId.toString(), nextOffset) == 1) { "文件队列记录不存在，未推进续传偏移" }
    }
}

class RoomDatasetPageStore(
    private val dao: DatasetDao,
    private val clock: Clock,
) : DatasetPageStore {
    override fun apply(
        datasetCode: String,
        rows: List<DownloadedDatasetRow>,
        deletedIds: List<String>,
        cursor: Long?,
    ) {
        dao.applyPage(
            datasetCode,
            rows.map { row -> DatasetRowEntity(datasetCode, row.id, row.version, row.syncSeq, row.json, clock.instant()) },
            deletedIds,
            cursor,
        )
    }

    override fun cursor(datasetCode: String): Long? = dao.cursor(datasetCode)?.cursor

    override fun localVersions(datasetCode: String): List<LocalVersion> =
        dao.versions(datasetCode).map { LocalVersion(it.entityId, it.version) }

    override fun initialIncrementalCursors(): Map<String, Long> = dao.incrementalCursors().associate { it.datasetCode to it.cursor }

    override fun initialWindowedVersions(): Map<String, List<LocalVersion>> = dao.windowedDatasetCodes().associateWith(::localVersions)
}

class RoomOfflineCredentialSnapshotStore(
    private val dao: CredentialDao,
) : OfflineCredentialSnapshotStore {
    override fun replace(
        credentials: List<OfflineCredential>,
        synchronizedAt: java.time.Instant,
        validUntil: java.time.Instant,
        sharedSessionIdleSeconds: Long,
    ) {
        require(sharedSessionIdleSeconds > 0) { "共用终端空闲退出时长必须为正数" }
        dao.replaceSnapshot(
            CredentialSnapshotEntity(
                synchronizedAt = synchronizedAt,
                validUntil = validUntil,
                sharedSessionIdleSeconds = sharedSessionIdleSeconds,
            ),
            credentials.map { credential ->
                com.plant.eam.app.database.OfflineCredentialEntity(
                    userId = credential.userId.toString(),
                    displayName = credential.name,
                    empNo = credential.empNo,
                    qrHash = credential.qrHash,
                    cardHash = credential.cardHash,
                    cardSalt = credential.cardSalt,
                    pinHash = credential.pinHash,
                    expiresAt = credential.expiresAt,
                    synchronizedAt = synchronizedAt,
                )
            },
        )
    }

    fun load(): OfflineCredentialSnapshot? {
        val snapshot = dao.snapshot() ?: return null
        val validUntil = snapshot.validUntil ?: return null
        val sharedSessionIdleSeconds = snapshot.sharedSessionIdleSeconds?.takeIf { it > 0 } ?: return null
        val credentials =
            dao.credentials().map { row ->
                OfflineCredential(
                    UUID.fromString(row.userId),
                    row.qrHash,
                    row.cardHash,
                    row.cardSalt,
                    row.pinHash,
                    row.expiresAt,
                    name = row.displayName,
                    empNo = row.empNo,
                )
            }
        return OfflineCredentialSnapshot(snapshot.synchronizedAt, validUntil, credentials, sharedSessionIdleSeconds)
    }
}

class RoomNotificationInboxStore(
    private val dao: NotificationDao,
    private val clock: Clock,
) : NotificationInboxStore {
    override fun persist(
        messageId: UUID,
        recipientUserId: UUID,
        content: String,
    ) {
        val messageIdText = messageId.toString()
        val userIdText = recipientUserId.toString()
        val inserted =
            dao.persist(
                NotificationEntity(
                    messageId = messageIdText,
                    recipientUserId = userIdText,
                    content = content,
                    receivedAt = clock.instant(),
                ),
            )
        if (inserted == -1L) check(dao.get(messageIdText, userIdText)?.content == content) { "重复通知内容不一致" }
    }
}

private fun QueuedOperation.toEntity(owner: String) =
    OperationEntity(
        seq = seq,
        opId = opId.toString(),
        ownerKey = owner,
        opType = opType,
        entityId = entityId,
        payload = payload,
        fileIdsJson = ListStringCodec.encode(fileIds),
        deviceTime = deviceTime,
        status = status,
        lastError = lastError,
    )

private fun OperationEntity.toQueuedOperation() =
    QueuedOperation(
        opId = UUID.fromString(opId),
        seq = seq,
        opType = opType,
        entityId = entityId,
        payload = payload,
        fileIds = ListStringCodec.decode(fileIdsJson),
        deviceTime = deviceTime,
        status = status,
        lastError = lastError,
    )

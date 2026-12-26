package com.plant.eam.app.sync

import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.UUID

enum class OperationResultStatus { APPLIED, DUPLICATE, REJECTED, RETRY, PENDING_REVIEW }

data class QueuedOperation(
    val opId: UUID,
    val seq: Long,
    val opType: String,
    val entityId: String,
    val payload: String,
    val fileIds: List<String>,
    val deviceTime: Instant,
    val status: String = "PENDING",
    val lastError: String? = null,
)

data class SyncOperationRequest(
    val opId: UUID,
    val seq: Long,
    val opType: String,
    val entityId: String,
    val payload: String,
    val fileIds: List<String>,
    val deviceTime: Instant,
)

interface OperationQueueStore {
    fun append(operation: QueuedOperation): QueuedOperation

    fun listPending(limit: Int): List<QueuedOperation>

    fun find(opId: UUID): QueuedOperation?

    fun transition(
        current: QueuedOperation,
        next: QueuedOperation?,
    ): Boolean

    fun pendingCount(): Int
}

class InMemoryOperationQueueStore : OperationQueueStore {
    private val operations = linkedMapOf<UUID, QueuedOperation>()
    private var nextSeq = 1L

    @Synchronized
    override fun append(operation: QueuedOperation): QueuedOperation {
        val persisted = operation.copy(seq = nextSeq++)
        operations[persisted.opId] = persisted
        return persisted
    }

    @Synchronized
    override fun listPending(limit: Int): List<QueuedOperation> =
        operations.values
            .filter { it.status == "PENDING" || it.status == "RETRY" || it.status == "SENDING" }
            .sortedBy { it.seq }
            .take(limit)

    @Synchronized
    override fun find(opId: UUID): QueuedOperation? = operations[opId]

    @Synchronized
    override fun transition(
        current: QueuedOperation,
        next: QueuedOperation?,
    ): Boolean {
        if (operations[current.opId] != current) return false
        if (next == null) {
            operations.remove(current.opId)
        } else {
            operations[current.opId] = current.copy(status = next.status, lastError = next.lastError)
        }
        return true
    }

    @Synchronized
    override fun pendingCount(): Int = operations.values.count { it.status in setOf("PENDING", "RETRY", "SENDING") }
}

internal const val WORK_ORDER_START = "maint.wo.start"

class OperationQueue(
    private val store: OperationQueueStore,
    private val clock: Clock = Clock.systemUTC(),
    private val random: SecureRandom = SecureRandom(),
) {
    fun enqueue(
        opType: String,
        entityId: String,
        payload: String,
        fileIds: List<String>,
        deviceTime: Instant,
        requiresOnline: Boolean,
        isOnline: Boolean = true,
    ): QueuedOperation {
        require(opType.matches(Regex("[a-z][a-z0-9-]*(\\.[a-z][a-z0-9-]*)+"))) { "操作类型无效" }
        require(entityId.isNotBlank()) { "操作对象编号不能为空" }
        if (opType == WORK_ORDER_START || (requiresOnline && !isOnline)) throw OnlineOnlyOperationException()
        if (opType == WORK_ORDER_COMPLETE) requireFullRepair(payload, fileIds)
        return store.append(
            QueuedOperation(
                opId = UuidV7Generator.generate(clock.instant(), random),
                seq = 0,
                opType = opType,
                entityId = entityId,
                payload = payload,
                fileIds = fileIds.toList(),
                deviceTime = deviceTime,
            ),
        )
    }

    internal fun awaitingReview(id: UUID): QueuedOperation? = store.find(id)?.takeIf { it.status == "PENDING_REVIEW" }

    fun pending(): List<QueuedOperation> = store.listPending(Int.MAX_VALUE)

    fun nextBatch(limit: Int = MAX_BATCH): List<QueuedOperation> {
        require(limit in 1..MAX_BATCH) { "同步批次必须在 1 到 50 项之间" }
        return store.listPending(limit)
    }

    fun request(operations: List<QueuedOperation>): List<SyncOperationRequest> {
        require(operations.size <= MAX_BATCH) { "同步批次超过 50 项" }
        if (operations.any { it.opType == WORK_ORDER_START }) throw OnlineOnlyOperationException()
        return operations.sortedBy { it.seq }.map {
            SyncOperationRequest(it.opId, it.seq, it.opType, it.entityId, it.payload, it.fileIds, it.deviceTime)
        }
    }

    fun recordResult(
        opId: UUID,
        status: OperationResultStatus,
        message: String? = null,
        originalStatus: String? = null,
    ) {
        settle(opId, status, message, originalStatus, false)
    }

    // Q-649 迟到的普通响应不能替代原号显式核对，也不能让已经隔离的冲突自动重传。
    internal fun settle(
        opId: UUID,
        status: OperationResultStatus,
        message: String?,
        originalStatus: String?,
        reviewed: Boolean,
    ): Boolean {
        val operation = store.find(opId) ?: return false
        if (reviewed) {
            if (operation.status != "PENDING_REVIEW") return false
        } else if (operation.status !in setOf("PENDING", "RETRY", "SENDING")) {
            return false
        }
        val next =
            when (status) {
                OperationResultStatus.APPLIED -> null
                OperationResultStatus.DUPLICATE -> duplicate(operation, originalStatus, message)
                OperationResultStatus.REJECTED -> operation.copy(status = "REJECTED", lastError = message)
                OperationResultStatus.PENDING_REVIEW -> operation.copy(status = "PENDING_REVIEW", lastError = message)
                OperationResultStatus.RETRY -> operation.copy(status = "RETRY", lastError = message)
            }
        return store.transition(operation, next) && next == null
    }

    private fun duplicate(
        operation: QueuedOperation,
        originalStatus: String?,
        message: String?,
    ): QueuedOperation? =
        when (originalStatus) {
            "APPLIED" -> null
            "REJECTED" -> operation.copy(status = "REJECTED", lastError = message)
            else -> operation.copy(status = "UNVERIFIED", lastError = "原处理结果待核实")
        }

    fun pendingCount(): Int = store.pendingCount()

    fun markSending(opId: UUID) {
        val operation = checkNotNull(store.find(opId)) { "待传操作已办理" }
        check(operation.status == "PENDING" || operation.status == "RETRY" || operation.status == "SENDING") {
            "只有待传操作可以进入发送状态"
        }
        check(store.transition(operation, operation.copy(status = "SENDING"))) { "待传状态已变化" }
    }

    private companion object {
        const val MAX_BATCH = 50
    }
}

class OnlineOnlyOperationException : IllegalStateException("此操作需要联网，未加入离线队列")

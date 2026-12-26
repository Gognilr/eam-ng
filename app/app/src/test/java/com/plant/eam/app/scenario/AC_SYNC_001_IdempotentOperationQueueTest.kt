@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.sync.InMemoryOperationQueueStore
import com.plant.eam.app.sync.OperationQueue
import com.plant.eam.app.sync.OperationResultStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

@DisplayName("AC-SYNC-001 APPLIED 与 DUPLICATE 只删除已确认的同一 UUIDv7 操作")
class AC_SYNC_001_IdempotentOperationQueueTest {
    @Test
    fun pendingReviewSurvivesRestart() {
        val store = InMemoryOperationQueueStore()
        val item = OperationQueue(store).enqueue("demo.record.submit", "entity-1", "{}", listOf("attachment-1"), Instant.EPOCH, false)
        OperationQueue(store).recordResult(item.opId, OperationResultStatus.valueOf("PENDING_REVIEW"))
        assertTrue(OperationQueue(store).nextBatch().isEmpty())
        assertEquals("PENDING_REVIEW", store.find(item.opId)?.status)
        assertEquals(item.fileIds, store.find(item.opId)?.fileIds)
    }

    @Test
    fun missingReceiptIsQuarantinedAfterRestart() {
        val storage = InMemoryOperationQueueStore()
        val original = OperationQueue(storage).enqueue("demo.record.submit", "entity-1", "{}", emptyList(), Instant.EPOCH, false)
        val restarted = OperationQueue(storage)
        restarted.recordResult(original.opId, OperationResultStatus.DUPLICATE)
        assertEquals("UNVERIFIED", storage.find(original.opId)?.status)
        assertTrue(restarted.nextBatch().isEmpty())
    }

    @Test
    fun `重启后保持同一操作编号且 APPLIED 和 DUPLICATE 删除幂等`() {
        val storage = InMemoryOperationQueueStore()
        val queue = OperationQueue(storage)
        val first = queue.enqueue("demo.record.submit", "entity-1", "{}", emptyList(), Instant.EPOCH, false, false)
        val restarted = OperationQueue(storage)

        assertEquals(7, first.opId.version())
        assertEquals(first.opId, restarted.pending().first().opId)
        restarted.recordResult(first.opId, OperationResultStatus.DUPLICATE, originalStatus = "APPLIED")
        restarted.recordResult(first.opId, OperationResultStatus.DUPLICATE, originalStatus = "APPLIED")
        assertTrue(restarted.pending().isEmpty())
        assertEquals(null, storage.find(first.opId))
    }

    @Test
    fun rejectedAndInvalidReceiptsStayLocal() {
        val storage = InMemoryOperationQueueStore()
        val queue = OperationQueue(storage)
        for (status in listOf("REJECTED", "RETRY", "unknown")) {
            val id = queue.enqueue("demo.record.submit", "entity-1", "{}", emptyList(), Instant.EPOCH, false).opId
            queue.recordResult(id, OperationResultStatus.DUPLICATE, "原因", status)
            val saved = requireNotNull(storage.find(id))
            assertEquals(if (status == "REJECTED") "REJECTED" else "UNVERIFIED", saved.status)
            assertEquals(if (status == "REJECTED") "原因" else "原处理结果待核实", saved.lastError)
        }
        assertTrue(queue.nextBatch().isEmpty())
    }

    @Test
    fun `按本地序号分批且不超过协议五十项`() {
        val queue = OperationQueue(InMemoryOperationQueueStore())
        repeat(51) { queue.enqueue("demo.record.submit", "entity-$it", "{}", emptyList(), Instant.EPOCH, false, false) }

        assertEquals((1L..50L).toList(), queue.nextBatch().map { it.seq })
        assertEquals(51, queue.pending().size)
    }

    @Test
    fun lateTransportFailureCannotReopenOrDiscardConflict() {
        for (result in listOf(OperationResultStatus.REJECTED, OperationResultStatus.PENDING_REVIEW, OperationResultStatus.DUPLICATE)) {
            val storage = InMemoryOperationQueueStore()
            val queue = OperationQueue(storage)
            val peer = OperationQueue(storage)
            val item = queue.enqueue("maint.wo.report", "old", "{}", listOf("photo"), Instant.EPOCH, false)
            queue.markSending(item.opId)
            peer.markSending(item.opId)
            queue.recordResult(item.opId, result, "服务器结论")
            val before = requireNotNull(storage.find(item.opId))
            peer.recordResult(item.opId, OperationResultStatus.RETRY, "迟到的网络错误")
            assertEquals(before, storage.find(item.opId))
            peer.recordResult(item.opId, OperationResultStatus.DUPLICATE, originalStatus = "APPLIED")
            assertEquals(before, storage.find(item.opId))
            assertTrue(OperationQueue(storage).nextBatch().isEmpty())
        }
    }
}

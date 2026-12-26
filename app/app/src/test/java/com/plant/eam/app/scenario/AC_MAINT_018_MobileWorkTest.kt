@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.sync.InMemoryOperationQueueStore
import com.plant.eam.app.sync.MobilePullRequest
import com.plant.eam.app.sync.MobileSyncGateway
import com.plant.eam.app.sync.OnlineOnlyOperationException
import com.plant.eam.app.sync.OperationQueue
import com.plant.eam.app.sync.OperationResultStatus
import com.plant.eam.app.sync.QueuedOperation
import com.plant.eam.app.sync.SyncOperationJson
import com.plant.eam.app.sync.SyncOperationResult
import com.plant.eam.app.sync.SyncPushClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

@DisplayName("AC-MAINT-018 开工只在线办理，不得从维修队列补传")
class AC_MAINT_018_MobileWorkTest {
    @Test
    fun startCannotEnterQueue() {
        val queue = OperationQueue(InMemoryOperationQueueStore())
        for (online in listOf(false, true)) {
            assertThrows(OnlineOnlyOperationException::class.java) {
                queue.enqueue("maint.wo.start", "order", "{}", emptyList(), Instant.EPOCH, requiresOnline = false, isOnline = online)
            }
        }
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun oldStartCannotPushOrBlockValidRecords() {
        val store = InMemoryOperationQueueStore()
        val start = store.append(QueuedOperation(UUID.randomUUID(), 0, "maint.wo.start", "order", "{}", listOf("file"), Instant.EPOCH))
        val review = store.append(start.copy(opId = UUID.randomUUID(), status = "PENDING_REVIEW"))
        val queue = OperationQueue(store)
        val valid = queue.enqueue("maint.wo.report", "equipment", "{}", emptyList(), Instant.EPOCH, false)
        val sent = mutableListOf<String>()
        val gateway =
            object : MobileSyncGateway {
                override fun pull(request: MobilePullRequest): Nothing = error("禁止下拉")

                override fun push(operations: List<SyncOperationJson>): List<SyncOperationResult> =
                    operations.map {
                        sent.add(it.opId)
                        SyncOperationResult(it.opId, OperationResultStatus.APPLIED, null, null)
                    }
            }
        val client = SyncPushClient(gateway, queue) { it.isEmpty() }
        assertThrows(OnlineOnlyOperationException::class.java) { queue.request(listOf(start)) }
        assertEquals(1, client.pushNextBatch())
        assertEquals(0, client.recoverReviewed(review.opId))
        assertEquals(listOf(valid.opId.toString()), sent)
        assertEquals("REJECTED", store.find(start.opId)?.status)
        assertEquals(start.fileIds, store.find(start.opId)?.fileIds)
        assertEquals(review, store.find(review.opId))
        assertTrue(queue.pending().isEmpty())
    }
}

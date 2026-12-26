@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.sync.InMemoryOperationQueueStore
import com.plant.eam.app.sync.OnlineOnlyOperationException
import com.plant.eam.app.sync.OperationQueue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("AC-SYNC-004 离线且 requiresOnline 的操作不进入待传队列")
class AC_SYNC_004_OnlineOnlyOperationTest {
    @Test
    fun `联网要求来自服务器元数据且离线拒绝入队`() {
        val queue = OperationQueue(InMemoryOperationQueueStore())

        assertThrows(OnlineOnlyOperationException::class.java) {
            queue.enqueue("permit.issue", "permit-1", "{}", emptyList(), java.time.Instant.EPOCH, requiresOnline = true, isOnline = false)
        }
        assertTrue(queue.pending().isEmpty())
    }
}

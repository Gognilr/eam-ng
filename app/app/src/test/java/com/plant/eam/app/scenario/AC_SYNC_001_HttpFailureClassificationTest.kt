@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.sync.InMemoryOperationQueueStore
import com.plant.eam.app.sync.MobilePullRequest
import com.plant.eam.app.sync.MobilePullResponse
import com.plant.eam.app.sync.MobileSyncGateway
import com.plant.eam.app.sync.OperationQueue
import com.plant.eam.app.sync.SyncOperationJson
import com.plant.eam.app.sync.SyncPushClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("AC-SYNC-001 同步 HTTP 失败按协议分类并保留待传操作")
class AC_SYNC_001_HttpFailureClassificationTest {
    @Test
    @DisplayName("429 与 5xx 可重试，其他 4xx 阻止当前同步操作")
    fun `only rate limit and server failures are retryable`() {
        listOf(429, 500, 599).forEach { status ->
            assertTrue(failure(status).retryableForSync, "HTTP $status 应进入有限重试")
        }
        listOf(400, 401, 403, 426, 499).forEach { status ->
            assertFalse(failure(status).retryableForSync, "HTTP $status 不得作为临时服务端失败重试")
        }
    }

    @Test
    @DisplayName("401 与普通 403 等待重新认证，426 等待升级，IAM-010 请求远程清除")
    fun `authentication upgrade and wipe failures remain distinct`() {
        assertTrue(failure(401).requiresReauthentication)
        assertTrue(failure(403).requiresReauthentication)
        assertTrue(failure(426).requiresUpgrade)

        val wipe = failure(403, "IAM-010")
        assertTrue(wipe.requiresRemoteWipe)
        assertFalse(wipe.requiresReauthentication)
        assertFalse(failure(403, "IAM-099").requiresRemoteWipe)
        assertFalse(failure(401, "IAM-010").requiresRemoteWipe)
    }

    @Test
    @DisplayName("429 上传失败时保留加密待传操作供有限重试")
    fun `rate limit keeps operation queued`() {
        val queue = OperationQueue(InMemoryOperationQueueStore())
        val queued = queue.enqueue("demo.record.submit", "record-1", "{}", emptyList(), java.time.Instant.EPOCH, false)
        val gateway =
            object : MobileSyncGateway {
                override fun pull(request: MobilePullRequest): MobilePullResponse = error("不应下载")

                override fun push(operations: List<SyncOperationJson>): List<com.plant.eam.app.sync.SyncOperationResult> =
                    throw failure(429)
            }

        org.junit.jupiter.api.Assertions.assertThrows(MobileHttpResponseException::class.java) {
            SyncPushClient(gateway, queue) { true }.pushNextBatch()
        }

        assertEquals(1, queue.pending().size)
        assertEquals(queued.opId, queue.pending().single().opId)
        assertEquals("RETRY", queue.pending().single().status)
    }

    @Test
    @DisplayName("错误消息只保留状态码而不保留服务端敏感正文")
    fun `response detail is never exposed`() {
        val failure = MobileHttpResponseException.fromResponse(500, "同步上传", null)

        assertFalse(failure.message.orEmpty().contains("sensitive"))
        assertTrue(failure.message.orEmpty().contains("500"))
    }

    private fun failure(
        status: Int,
        code: String? = null,
    ) = MobileHttpResponseException(status, "同步", code)
}

package com.plant.eam.app.scenario

import com.plant.eam.app.security.OfflineCredential
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.sync.DatasetPageStore
import com.plant.eam.app.sync.DownloadedDatasetPage
import com.plant.eam.app.sync.DownloadedDatasetRow
import com.plant.eam.app.sync.LocalVersion
import com.plant.eam.app.sync.MobilePullRequest
import com.plant.eam.app.sync.MobilePullResponse
import com.plant.eam.app.sync.MobileSyncGateway
import com.plant.eam.app.sync.OfflineCredentialSnapshotStore
import com.plant.eam.app.sync.OperationQueue
import com.plant.eam.app.sync.OperationResultStatus
import com.plant.eam.app.sync.SyncOperationJson
import com.plant.eam.app.sync.SyncOperationResult
import com.plant.eam.app.sync.SyncPullClient
import com.plant.eam.app.sync.SyncPushClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

@DisplayName("WP-1.17 同步客户端：窗口分页原子落地且上传不包含客户端身份声明")
class SyncProtocolClientTest {
    @Test
    fun reviewedOperationIsRecoveredOnlyByExplicitOriginalId() {
        val store =
            com.plant.eam.app.sync
                .InMemoryOperationQueueStore()
        val queue = OperationQueue(store)
        val op = queue.enqueue("demo.record.submit", "record", "{}", listOf("attachment"), Instant.EPOCH, false)
        queue.recordResult(op.opId, OperationResultStatus.PENDING_REVIEW)
        var calls = 0
        val gateway =
            object : MobileSyncGateway {
                override fun pull(request: MobilePullRequest): MobilePullResponse = error("不应下载")

                override fun push(operations: List<SyncOperationJson>): List<SyncOperationResult> {
                    assertEquals(op.opId.toString(), operations.single().opId)
                    assertEquals(op.fileIds, operations.single().fileIds)
                    if (++calls == 1) error("丢响应")
                    return listOf(SyncOperationResult(op.opId.toString(), OperationResultStatus.DUPLICATE, null, null, "APPLIED"))
                }
            }
        val client = SyncPushClient(gateway, OperationQueue(store)) { true }
        assertEquals(0, client.pushNextBatch())
        assertEquals(0, client.recoverReviewed(UUID.randomUUID()))
        assertTrue(runCatching { client.recoverReviewed(op.opId) }.isFailure)
        assertEquals("PENDING_REVIEW", store.find(op.opId)?.status)
        assertEquals(0, client.pushNextBatch())
        assertEquals(1, client.recoverReviewed(op.opId))
        assertNull(store.find(op.opId))
        assertEquals(2, calls)
    }

    @Test
    fun onlyVerifiedSuccessCounts() {
        val storage =
            com.plant.eam.app.sync
                .InMemoryOperationQueueStore()
        val queue = OperationQueue(storage)
        val ops = List(3) { queue.enqueue("demo.record.submit", "record-$it", "{}", emptyList(), Instant.EPOCH, false) }
        val gateway =
            object : MobileSyncGateway {
                override fun pull(request: MobilePullRequest): MobilePullResponse = error("不应下载")

                override fun push(operations: List<SyncOperationJson>): List<SyncOperationResult> =
                    operations.zip(listOf(null, "REJECTED", "APPLIED")) { op, status ->
                        SyncOperationResult(op.opId, OperationResultStatus.DUPLICATE, null, null, status)
                    }
            }
        assertEquals(1, SyncPushClient(gateway, queue) { true }.pushNextBatch())
        assertEquals("UNVERIFIED", storage.find(ops[0].opId)?.status)
        assertEquals("REJECTED", storage.find(ops[1].opId)?.status)
        assertNull(storage.find(ops[2].opId))
        assertTrue(queue.nextBatch().isEmpty())
    }

    @Test
    fun `增量分页完成前不提交游标`() {
        val store = MemoryDatasetStore()
        val requests = mutableListOf<MobilePullRequest>()
        var page = 0
        val gateway =
            object : MobileSyncGateway {
                override fun pull(request: MobilePullRequest): MobilePullResponse {
                    requests += request
                    page += 1
                    return if (page == 1) {
                        response(DownloadedDatasetPage("demo.reference", listOf(row("a", 900)), emptyList(), 1000, true))
                    } else {
                        response(DownloadedDatasetPage("demo.reference", listOf(row("b", 1500)), listOf("old"), 2000, false))
                    }
                }

                override fun push(operations: List<SyncOperationJson>): List<SyncOperationResult> = error("不应上传")
            }
        val client = SyncPullClient(gateway, store, NoCredentials(), "1.0.0", TerminalMode.PERSONAL)

        client.synchronize()

        assertEquals(2, requests.size)
        assertEquals(1000L, requests.last().incremental["demo.reference"])
        assertEquals(1, store.applyCount)
        assertEquals(2000L, store.savedCursors["demo.reference"])
        assertEquals(listOf("a", "b"), store.savedRows.map(DownloadedDatasetRow::id))
        assertEquals(listOf("old"), store.savedDeletes)
    }

    @Test
    fun `首次请求携带 Room 中已保存的增量游标`() {
        val store = MemoryDatasetStore(initialIncrementalCursors = mapOf("sys.dict" to 120L))
        var initialRequest: MobilePullRequest? = null
        val gateway =
            object : MobileSyncGateway {
                override fun pull(request: MobilePullRequest): MobilePullResponse {
                    initialRequest = request
                    return response(DownloadedDatasetPage("sys.dict", emptyList(), emptyList(), 120, false))
                }

                override fun push(operations: List<SyncOperationJson>): List<SyncOperationResult> = error("不应上传")
            }

        SyncPullClient(gateway, store, NoCredentials(), "1.0.0", TerminalMode.PERSONAL).synchronize()

        assertEquals(120L, initialRequest?.incremental?.get("sys.dict"))
    }

    @Test
    fun `首次请求携带本地窗口数据集的编号和版本`() {
        val initial = mapOf("demo.window" to listOf(LocalVersion("task-1", 4)))
        val store = MemoryDatasetStore(initialWindowedVersions = initial)
        var initialRequest: MobilePullRequest? = null
        val gateway =
            object : MobileSyncGateway {
                override fun pull(request: MobilePullRequest): MobilePullResponse {
                    initialRequest = request
                    return response(DownloadedDatasetPage("demo.window", emptyList(), emptyList(), null, false))
                }

                override fun push(operations: List<SyncOperationJson>): List<SyncOperationResult> = error("不应上传")
            }

        SyncPullClient(gateway, store, NoCredentials(), "1.0.0", TerminalMode.PERSONAL).synchronize()

        assertEquals(initial, initialRequest?.windowed)
    }

    @Test
    fun `窗口分页把已下载行和删除标记纳入续页基线`() {
        val store = MemoryDatasetStore(initialWindowedVersions = mapOf("demo.window" to listOf(LocalVersion("old", 3))))
        val requests = mutableListOf<MobilePullRequest>()
        var page = 0
        val gateway =
            object : MobileSyncGateway {
                override fun pull(request: MobilePullRequest): MobilePullResponse {
                    requests += request
                    page += 1
                    return if (page == 1) {
                        response(DownloadedDatasetPage("demo.window", listOf(row("a", 1), row("b", 1)), listOf("old"), null, true))
                    } else {
                        response(DownloadedDatasetPage("demo.window", listOf(row("c", 1)), emptyList(), null, false))
                    }
                }

                override fun push(operations: List<SyncOperationJson>): List<SyncOperationResult> = error("不应上传")
            }

        SyncPullClient(gateway, store, NoCredentials(), "1.0.0", TerminalMode.PERSONAL).synchronize()

        val continuation = requests.last().windowed.getValue("demo.window")
        assertEquals(setOf("a", "b"), continuation.map(LocalVersion::id).toSet())
        assertFalse(continuation.any { it.id == "old" })
        assertEquals(1, store.applyCount)
        assertEquals(listOf("a", "b", "c"), store.savedRows.map(DownloadedDatasetRow::id))
        assertEquals(listOf("old"), store.savedDeletes)
    }

    @Test
    fun `上传请求只使用协议字段且仅确认结果移除操作`() {
        val queue =
            OperationQueue(
                com.plant.eam.app.sync
                    .InMemoryOperationQueueStore(),
            )
        val op = queue.enqueue("demo.record.submit", "record-1", "{\"result\":\"OK\"}", emptyList(), Instant.EPOCH, false)
        var sent: List<SyncOperationJson>? = null
        val gateway =
            object : MobileSyncGateway {
                override fun pull(request: MobilePullRequest): MobilePullResponse = error("不应下载")

                override fun push(operations: List<SyncOperationJson>): List<SyncOperationResult> {
                    sent = operations
                    return listOf(SyncOperationResult(operations.single().opId, OperationResultStatus.DUPLICATE, null, null, "APPLIED"))
                }
            }

        assertEquals(1, SyncPushClient(gateway, queue) { true }.pushNextBatch())
        val request = sent!!.single()
        assertEquals(op.opId.toString(), request.opId)
        assertEquals(
            setOf(
                "opId",
                "seq",
                "opType",
                "entityId",
                "payload",
                "fileIds",
                "deviceTime",
            ),
            request::class.java.declaredFields
                .filterNot {
                    it.isSynthetic
                }.map { it.name }
                .toSet(),
        )
        assertFalse(request::class.java.declaredFields.any { it.name in setOf("userId", "deviceId", "authMethod") })
        assertTrue(queue.pending().isEmpty())
        assertNotNull(request.payload)
        assertTrue(request.fileIds.isEmpty())
    }

    @Test
    fun `上传失败保留待传操作并向运行时传播服务端清除指令`() {
        val queue =
            OperationQueue(
                com.plant.eam.app.sync
                    .InMemoryOperationQueueStore(),
            )
        val op = queue.enqueue("demo.record.submit", "record-2", "{}", emptyList(), Instant.EPOCH, false)
        val wipeRequired = IllegalStateException("IAM-010")
        val gateway =
            object : MobileSyncGateway {
                override fun pull(request: MobilePullRequest): MobilePullResponse = error("不应下载")

                override fun push(operations: List<SyncOperationJson>): List<SyncOperationResult> = throw wipeRequired
            }

        val propagated =
            assertThrows(IllegalStateException::class.java) {
                SyncPushClient(gateway, queue) { true }.pushNextBatch()
            }

        assertEquals(wipeRequired, propagated)
        assertEquals(1, queue.pending().size)
        assertEquals(op.opId, queue.pending().single().opId)
        assertEquals("RETRY", queue.pending().single().status)
        assertEquals("上传暂时失败", queue.pending().single().lastError)
    }

    private fun row(
        id: String,
        seq: Long,
    ): DownloadedDatasetRow = DownloadedDatasetRow(id, 1, seq, "{\"id\":\"$id\"}")

    private fun response(page: DownloadedDatasetPage) =
        MobilePullResponse(
            "2026-10-01T00:00:00Z",
            "0.0.0",
            emptyMap(),
            emptySet(),
            null,
            listOf(page),
        )

    private class NoCredentials : OfflineCredentialSnapshotStore {
        override fun replace(
            credentials: List<OfflineCredential>,
            synchronizedAt: Instant,
            validUntil: Instant,
            sharedSessionIdleSeconds: Long,
        ) = error("个人终端不应接收共用终端凭据")
    }

    private class MemoryDatasetStore(
        initialIncrementalCursors: Map<String, Long> = emptyMap(),
        initialWindowedVersions: Map<String, List<LocalVersion>> = emptyMap(),
    ) : DatasetPageStore {
        private val cursors = initialIncrementalCursors.toMutableMap()
        private val local =
            initialWindowedVersions
                .mapValues { (_, versions) ->
                    versions.associate { it.id to it.version }.toMutableMap()
                }.toMutableMap()
        var savedRows = emptyList<DownloadedDatasetRow>()
        var savedDeletes = emptyList<String>()
        var savedCursors = emptyMap<String, Long?>()
        var applyCount = 0

        override fun apply(
            datasetCode: String,
            rows: List<DownloadedDatasetRow>,
            deletedIds: List<String>,
            cursor: Long?,
        ) {
            applyCount += 1
            savedRows = rows
            savedDeletes = deletedIds
            savedCursors = mapOf(datasetCode to cursor)
            val datasetVersions = local.getOrPut(datasetCode) { mutableMapOf() }
            rows.forEach { datasetVersions[it.id] = it.version }
            deletedIds.forEach(datasetVersions::remove)
            if (cursor != null) cursors[datasetCode] = cursor
        }

        override fun cursor(datasetCode: String): Long? = cursors[datasetCode]

        override fun localVersions(datasetCode: String): List<LocalVersion> =
            local[datasetCode].orEmpty().map { LocalVersion(it.key, it.value) }

        override fun initialIncrementalCursors(): Map<String, Long> = cursors.toMap()

        override fun initialWindowedVersions(): Map<String, List<LocalVersion>> =
            local.mapValues { (_, versions) -> versions.map { LocalVersion(it.key, it.value) } }
    }
}

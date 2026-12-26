@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.generated.api.MobileSyncControllerApi
import com.plant.eam.app.generated.model.DatasetResult
import com.plant.eam.app.generated.model.DatasetRow
import com.plant.eam.app.generated.model.PushResult
import com.plant.eam.app.generated.model.SyncDeviceStatusRequest
import com.plant.eam.app.generated.model.SyncPullRequest
import com.plant.eam.app.generated.model.SyncPushRequest
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.sync.DatasetPageStore
import com.plant.eam.app.sync.MinimumAppVersionException
import com.plant.eam.app.sync.MobilePullRequest
import com.plant.eam.app.sync.OfflineCredentialSnapshotStore
import com.plant.eam.app.sync.RetrofitMobileSyncGateway
import com.plant.eam.app.sync.SyncOperationJson
import com.plant.eam.app.sync.SyncPullClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import retrofit2.Response
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import com.plant.eam.app.generated.model.OfflineCredential as ApiOfflineCredential
import com.plant.eam.app.generated.model.OperationResult as ApiOperationResult
import com.plant.eam.app.generated.model.PullResult as ApiPullResult

@DisplayName("AC-SYNC-001 App 生成客户端与同步协议映射")
class AC_SYNC_001_AppGeneratedGatewayTest {
    @Test
    fun `服务端最低版本高于当前版本时不应用任何数据集`() {
        val api =
            RecordingApi(
                pullResult =
                    ApiPullResult(
                        serverTime = OffsetDateTime.parse("2026-10-01T08:00:00Z"),
                        minAppVersion = "1.3.0",
                        modules = emptyMap(),
                        permissions = emptyList(),
                        credentials = null,
                        credentialsValidUntil = null,
                        datasets =
                            listOf(
                                DatasetResult(
                                    code = "demo.reference",
                                    rows =
                                        listOf(
                                            DatasetRow(
                                                id = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"),
                                                version = 1,
                                                syncSeq = 1,
                                                fields = JsonObject(emptyMap()),
                                            ),
                                        ),
                                    deletes = emptyList(),
                                    cursor = 1,
                                    hasMore = false,
                                ),
                            ),
                    ),
            )
        val store = EmptyDatasetStore()
        val client =
            SyncPullClient(
                RetrofitMobileSyncGateway(api),
                store,
                RecordingSnapshotStore(),
                "1.2.9",
                TerminalMode.PERSONAL,
            )

        assertThrows(MinimumAppVersionException::class.java) { client.synchronize() }
        assertEquals(0, store.applyCount)
    }

    @Test
    fun `下载保留服务端时间凭据期限删除标记及任意 JSON 字段`() {
        val userId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
        val rowId = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")
        val deletedId = UUID.fromString("cccccccc-cccc-4ccc-8ccc-cccccccccccc")
        val validUntil = OffsetDateTime.parse("2026-10-02T08:00:00+08:00")
        val fields = JsonObject(mapOf("reading" to JsonPrimitive(42), "label" to JsonPrimitive("轴承")))
        val api =
            RecordingApi(
                pullResult =
                    ApiPullResult(
                        serverTime = OffsetDateTime.parse("2026-10-01T08:00:00+08:00"),
                        minAppVersion = "1.2.0",
                        modules = mapOf("inspection" to true),
                        permissions = listOf("inspection:task:view"),
                        credentials =
                            listOf(
                                ApiOfflineCredential(
                                    userId = userId,
                                    name = "人员",
                                    employeeNo = "E-1",
                                    qrHash = "qr-hash",
                                    cardHash = "card-hash",
                                    cardSalt = "card-salt",
                                    pinHash = "{argon2id}credential",
                                ),
                            ),
                        credentialsValidUntil = validUntil,
                        sharedSessionIdleSeconds = 420,
                        datasets =
                            listOf(
                                DatasetResult(
                                    code = "inspection.task",
                                    rows = listOf(DatasetRow(rowId, 7, 901, fields)),
                                    deletes = listOf(deletedId),
                                    cursor = 902,
                                    hasMore = false,
                                ),
                            ),
                    ),
            )
        val gateway = RetrofitMobileSyncGateway(api)

        val response =
            gateway.pull(
                MobilePullRequest(
                    appVersion = "1.2.0",
                    incremental = mapOf("sys.dict" to 4),
                    windowed =
                        mapOf(
                            "inspection.task" to
                                listOf(
                                    com.plant.eam.app.sync
                                        .LocalVersion(rowId.toString(), 6),
                                ),
                        ),
                ),
            )

        assertEquals("1.2.0", api.lastPull?.appVersion)
        assertEquals(4L, api.lastPull?.incremental?.get("sys.dict"))
        assertEquals(
            rowId,
            api.lastPull
                ?.windowed
                ?.get("inspection.task")
                ?.single()
                ?.id,
        )
        assertEquals(
            6L,
            api.lastPull
                ?.windowed
                ?.get("inspection.task")
                ?.single()
                ?.version,
        )
        assertEquals("2026-10-01T08:00+08:00", response.serverTime)
        assertEquals("1.2.0", response.minAppVersion)
        assertEquals(mapOf("inspection" to true), response.modules)
        assertEquals(setOf("inspection:task:view"), response.permissions)
        assertEquals(validUntil.toInstant(), response.credentialsValidUntil)
        assertEquals(420L, response.sharedSessionIdleSeconds)
        assertEquals(validUntil.toInstant(), response.credentials?.single()?.expiresAt)
        val page = response.datasets.single()
        assertEquals("inspection.task", page.code)
        assertEquals(rowId.toString(), page.rows.single().id)
        assertEquals(7L, page.rows.single().version)
        assertEquals(901L, page.rows.single().syncSeq)
        assertEquals(fields.toString(), page.rows.single().json)
        assertEquals(listOf(deletedId.toString()), page.deletes)
        assertEquals(902L, page.cursor)
        assertFalse(page.hasMore)
    }

    @Test
    fun `个人终端响应不要求也不接收共用终端离线凭据`() {
        val api =
            RecordingApi(
                pullResult =
                    ApiPullResult(
                        serverTime = OffsetDateTime.parse("2026-10-01T08:00:00Z"),
                        minAppVersion = "1.2.0",
                        modules = emptyMap(),
                        permissions = emptyList(),
                        credentials = null,
                        credentialsValidUntil = null,
                        datasets = emptyList(),
                    ),
            )

        val response = RetrofitMobileSyncGateway(api).pull(MobilePullRequest("1.2.0", emptyMap(), emptyMap()))

        assertNull(response.credentials)
        assertNull(response.credentialsValidUntil)
    }

    @Test
    fun `共用终端离线凭据截止时点缺失时在替换本地快照前拒绝`() {
        val api =
            RecordingApi(
                pullResult =
                    ApiPullResult(
                        serverTime = OffsetDateTime.parse("2026-10-01T08:00:00Z"),
                        minAppVersion = "1.2.0",
                        modules = emptyMap(),
                        permissions = emptyList(),
                        credentials = emptyList(),
                        credentialsValidUntil = null,
                        datasets = emptyList(),
                    ),
            )
        val snapshot = RecordingSnapshotStore()
        val client =
            SyncPullClient(
                RetrofitMobileSyncGateway(api),
                EmptyDatasetStore(),
                snapshot,
                "1.2.0",
                TerminalMode.SHARED,
            )

        assertThrows(IllegalStateException::class.java) { client.synchronize() }
        assertFalse(snapshot.replaced)
    }

    @Test
    fun `共用终端只持久化服务端下发的凭据快照有效截止时点`() {
        val serverTime = OffsetDateTime.parse("2026-10-01T08:00:00Z")
        val validUntil = OffsetDateTime.parse("2026-10-01T20:00:00Z")
        val api =
            RecordingApi(
                pullResult =
                    ApiPullResult(
                        serverTime = serverTime,
                        minAppVersion = "1.2.0",
                        modules = emptyMap(),
                        permissions = emptyList(),
                        credentials = emptyList(),
                        credentialsValidUntil = validUntil,
                        sharedSessionIdleSeconds = 420,
                        datasets = emptyList(),
                    ),
            )
        val snapshot = RecordingSnapshotStore()

        SyncPullClient(
            RetrofitMobileSyncGateway(api),
            EmptyDatasetStore(),
            snapshot,
            "1.2.0",
            TerminalMode.SHARED,
        ).synchronize()

        assertEquals(serverTime.toInstant(), snapshot.synchronizedAt)
        assertEquals(validUntil.toInstant(), snapshot.validUntil)
    }

    @Test
    fun `共用终端把服务端空闲时长随凭据快照保存`() {
        val api =
            RecordingApi(
                pullResult =
                    ApiPullResult(
                        serverTime = OffsetDateTime.parse("2026-10-01T08:00:00Z"),
                        minAppVersion = "1.2.0",
                        modules = emptyMap(),
                        permissions = emptyList(),
                        credentials = emptyList(),
                        credentialsValidUntil = OffsetDateTime.parse("2026-10-01T20:00:00Z"),
                        sharedSessionIdleSeconds = 420,
                        datasets = emptyList(),
                    ),
            )
        val snapshot = RecordingSnapshotStore()

        SyncPullClient(
            RetrofitMobileSyncGateway(api),
            EmptyDatasetStore(),
            snapshot,
            "1.2.0",
            TerminalMode.SHARED,
        ).synchronize()

        assertEquals(420L, snapshot.sharedSessionIdleSeconds)
    }

    @Test
    fun `共用终端同步响应缺少空闲时长时不替换凭据快照`() {
        val api =
            RecordingApi(
                pullResult =
                    ApiPullResult(
                        serverTime = OffsetDateTime.parse("2026-10-01T08:00:00Z"),
                        minAppVersion = "1.2.0",
                        modules = emptyMap(),
                        permissions = emptyList(),
                        credentials = emptyList(),
                        credentialsValidUntil = OffsetDateTime.parse("2026-10-01T20:00:00Z"),
                        datasets = emptyList(),
                    ),
            )
        val snapshot = RecordingSnapshotStore()

        assertThrows(IllegalStateException::class.java) {
            SyncPullClient(
                RetrofitMobileSyncGateway(api),
                EmptyDatasetStore(),
                snapshot,
                "1.2.0",
                TerminalMode.SHARED,
            ).synchronize()
        }
        assertFalse(snapshot.replaced)
    }

    @Test
    fun `上传序列化严格采用同步协议字段并映射服务端结果`() {
        val api =
            RecordingApi(
                pullResult =
                    ApiPullResult(
                        serverTime = OffsetDateTime.parse("2026-10-01T08:00:00Z"),
                        minAppVersion = "1.2.0",
                        modules = emptyMap(),
                        permissions = emptyList(),
                        credentials = null,
                        credentialsValidUntil = null,
                        datasets = emptyList(),
                    ),
                pushResult =
                    PushResult(
                        results = listOf(ApiOperationResult("op-1", "APPLIED", null, null)),
                    ),
            )
        val operation =
            SyncOperationJson(
                opId = "op-1",
                seq = 8,
                opType = "demo.submit",
                entityId = "record-1",
                payload = Json.parseToJsonElement("""{"value":true}"""),
                fileIds = listOf("file-1"),
                deviceTime = "2026-10-01T00:00:00Z",
            )

        val result = RetrofitMobileSyncGateway(api).push(listOf(operation))

        assertEquals(3, api.lastPush!!.receiptVersion)
        val serializedOperation = api.lastPush!!.ops.single() as JsonObject
        assertEquals(setOf("opId", "seq", "opType", "entityId", "payload", "fileIds", "deviceTime"), serializedOperation.keys)
        assertFalse(serializedOperation.keys.any { it in setOf("userId", "deviceId", "authMethod") })
        assertEquals("op-1", serializedOperation["opId"]?.let { (it as JsonPrimitive).content })
        assertEquals("record-1", serializedOperation["entityId"]?.let { (it as JsonPrimitive).content })
        assertEquals("APPLIED", result.single().status.name)
        assertEquals("op-1", result.single().opId)
    }

    private class RecordingApi(
        private val pullResult: ApiPullResult,
        private val pushResult: PushResult = PushResult(emptyList()),
    ) : MobileSyncControllerApi {
        var lastPull: SyncPullRequest? = null
        var lastPush: SyncPushRequest? = null

        override suspend fun pull(syncPullRequest: SyncPullRequest): Response<ApiPullResult> {
            lastPull = syncPullRequest
            return Response.success(pullResult)
        }

        override suspend fun push(syncPushRequest: SyncPushRequest): Response<PushResult> {
            lastPush = syncPushRequest
            return Response.success(pushResult)
        }

        override suspend fun status(syncDeviceStatusRequest: SyncDeviceStatusRequest): Response<Unit> = Response.success(Unit)
    }

    private class RecordingSnapshotStore : OfflineCredentialSnapshotStore {
        var replaced = false
        var synchronizedAt: Instant? = null
        var validUntil: Instant? = null
        var sharedSessionIdleSeconds: Long? = null

        override fun replace(
            credentials: List<com.plant.eam.app.security.OfflineCredential>,
            synchronizedAt: Instant,
            validUntil: Instant,
            sharedSessionIdleSeconds: Long,
        ) {
            replaced = true
            this.synchronizedAt = synchronizedAt
            this.validUntil = validUntil
            this.sharedSessionIdleSeconds = sharedSessionIdleSeconds
        }
    }

    private class EmptyDatasetStore : DatasetPageStore {
        var applyCount = 0

        override fun apply(
            datasetCode: String,
            rows: List<com.plant.eam.app.sync.DownloadedDatasetRow>,
            deletedIds: List<String>,
            cursor: Long?,
        ) {
            applyCount += 1
        }

        override fun cursor(datasetCode: String): Long? = null

        override fun localVersions(datasetCode: String): List<com.plant.eam.app.sync.LocalVersion> = emptyList()
    }
}

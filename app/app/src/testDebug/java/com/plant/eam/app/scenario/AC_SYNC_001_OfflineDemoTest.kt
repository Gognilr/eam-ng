@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.DemoWindow
import com.plant.eam.app.ScopedPullGateway
import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.device.WatermarkLocation
import com.plant.eam.app.feature.demo.data.DemoDrafts
import com.plant.eam.app.feature.demo.data.DemoPhoto
import com.plant.eam.app.feature.demo.data.DemoRows
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.security.OfflineCredential
import com.plant.eam.app.sync.DownloadedDatasetPage
import com.plant.eam.app.sync.DownloadedDatasetRow
import com.plant.eam.app.sync.LocalVersion
import com.plant.eam.app.sync.MobilePullRequest
import com.plant.eam.app.sync.MobilePullResponse
import com.plant.eam.app.sync.MobileSyncGateway
import com.plant.eam.app.sync.SyncOperationJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@DisplayName("AC-SYNC-001 手机示例仅存本机，凭据与操作证明分开")
class AC_SYNC_001_OfflineDemoTest {
    private val time = Instant.parse("2026-01-01T02:00:00Z")
    private val expiry = time.plusSeconds(60)
    private val owner = "${UUID.randomUUID()}|fixture-pad"
    private val id = UUID.randomUUID().toString()
    private val other = UUID.randomUUID().toString()
    private val rows = Rows()
    private var current = true

    private fun open(
        key: String = owner,
        at: Instant = time,
    ) = DemoDrafts(rows, key, Clock.fixed(at, ZoneOffset.UTC)) { current }

    private fun page(
        name: String? = "模拟审批人",
        deletes: List<String> = emptyList(),
        more: Boolean = false,
    ) = DownloadedDatasetPage(
        "demo.approver",
        if (name == null) emptyList() else listOf(DownloadedDatasetRow(id, 77, 0, """{"displayName":"$name"}""")),
        deletes,
        null,
        more,
    )

    @Test
    @DisplayName("AC-SYNC-001 默认下拉不串用共用窗口，续页只请求示例选项，重登不发送本机记录")
    fun pullOnly() {
        val code = "demo.approver"
        val user = UUID.fromString(owner.substringBefore('|'))
        val drafts = open()
        val requests = mutableListOf<MobilePullRequest>()
        val wire =
            object : MobileSyncGateway {
                override fun pull(request: MobilePullRequest): MobilePullResponse {
                    requests += request
                    val pages =
                        when (requests.size) {
                            1 -> listOf(page(more = true), page().copy(code = "other"))
                            2 -> listOf(page(null))
                            3 -> listOf(page(null, listOf(id)))
                            else -> listOf(page())
                        }
                    return MobilePullResponse(
                        time.toString(),
                        "1.0.0",
                        mapOf("demo" to true),
                        emptySet(),
                        listOf(OfflineCredential(user, null, null, null, "fixture", expiry)),
                        pages,
                        expiry,
                        60,
                    )
                }

                override fun push(operations: List<SyncOperationJson>): Nothing = error("禁止上传")
            }
        val request = MobilePullRequest("1.0.0", emptyMap(), mapOf(code to listOf(LocalVersion(other, 33))))
        val gateway = ScopedPullGateway(wire, DemoWindow(drafts, user))
        assertEquals(
            "other",
            gateway
                .pull(request)
                .datasets
                .single()
                .code,
        )
        assertEquals(emptyList<LocalVersion>(), requests.first().windowed[code])
        assertEquals(setOf(code), requests[1].datasets)
        assertEquals(listOf(LocalVersion(id, 77)), requests[1].windowed[code])
        val record = drafts.save(drafts.newForm(), "单", "", id, DemoPhoto.capture(time, byteArrayOf(1)))
        assertTrue(gateway.pull(request).datasets.isEmpty())
        assertTrue(drafts.options().isEmpty())
        assertEquals(record, open().history().single())
        assertTrue(ScopedPullGateway(wire, null).pull(request).datasets.isEmpty())
        assertTrue(requests.last().windowed.isEmpty())
        assertEquals(4, requests.size)
    }

    @Test
    @DisplayName("AC-DEMO-010 首包格式错误或拒绝后关闭旧名单，单纯断网保留有效选项")
    fun failureBeforePage() {
        val drafts = open()
        val scoped = DemoWindow(drafts, UUID.fromString(owner.substringBefore('|')))
        val input = MobilePullRequest("1.0.0", emptyMap(), emptyMap())
        val denied = MobileHttpResponseException(403, "同步下载")
        val disconnected = IOException()
        for (failure in listOf(disconnected, denied, IllegalArgumentException("缺字段"))) {
            val wire =
                object : MobileSyncGateway {
                    override fun pull(request: MobilePullRequest): Nothing = throw failure

                    override fun push(operations: List<SyncOperationJson>): Nothing = error("禁止上传")
                }
            drafts.refresh(page(), time, expiry)
            assertEquals(failure, assertThrows(Exception::class.java) { scoped.pull(wire, input) })
            assertEquals(if (failure === disconnected) 1 else 0, drafts.options().size)
        }
    }

    @Test
    @DisplayName("AC-DEMO-010 分页用本人的最新版本，删项、缺名、迟到回包均不复活")
    fun window() {
        val drafts = open()
        drafts.refresh(page(more = true), time, expiry) { local ->
            assertEquals(listOf(LocalVersion(id, 77)), local)
            page(null, listOf(id))
        }
        assertTrue(drafts.options().isEmpty())
        drafts.refresh(page(), time, expiry)
        assertEquals("模拟审批人", drafts.options().single().name)
        assertEquals(listOf(LocalVersion(id, 77)), drafts.versions())
        assertTrue(open("$other|fixture-pad").versions().isEmpty())
        drafts.refresh(page(" "), time, expiry)
        assertTrue(drafts.options().isEmpty())
        drafts.refresh(page(), time, expiry)
        drafts.refresh(null, time, expiry)
        assertTrue(drafts.options().isEmpty())
        assertThrows(IllegalStateException::class.java) {
            drafts.refresh(page(more = true), time, expiry) {
                current = false
                page(null)
            }
        }
        current = true
        assertTrue(drafts.options().isEmpty())
    }

    @Test
    @DisplayName("AC-DEMO-003/007 原人原机重建后读回同一操作和照片，双击不覆盖")
    fun restart() {
        val drafts = open()
        drafts.refresh(page(), time, expiry)
        val form = drafts.newForm()
        val jpeg = ByteArray(600_000) { it.toByte() }
        val photo = DemoPhoto.capture(time.minusSeconds(1), jpeg)
        val saved = drafts.save(form, " 示例 ", "说明", id, photo)
        assertThrows(IllegalStateException::class.java) { drafts.save(form, "改写", "", id, null) }
        val reopened = open(at = time.plusSeconds(5))
        val record = reopened.history().single()
        assertEquals(saved, record)
        assertEquals(owner, record.owner)
        assertEquals(7, UUID.fromString(record.opId).version())
        assertEquals(7, UUID.fromString(record.entityId).version())
        assertNotEquals(record.entityId, record.opId)
        assertEquals(form, record.entityId)
        assertEquals(1L, record.seq)
        assertEquals("demo.request.create", record.opType)
        assertEquals(time.toString(), record.deviceTime)
        assertEquals(Json.parseToJsonElement("""{"title":" 示例 ","description":"说明","approverUserId":"$id"}""").jsonObject, record.payload)
        assertEquals(listOf(photo.fileId), record.fileIds)
        assertEquals(time.minusSeconds(1).toString(), record.capturedAt)
        assertEquals(photo.sha256, record.sha256)
        assertArrayEquals(jpeg, reopened.photo(record))
        for (stranger in listOf(open("$other|fixture-pad"), open("$owner-2"))) {
            assertTrue(stranger.history().isEmpty())
            assertTrue(stranger.options().isEmpty())
            assertThrows(IllegalStateException::class.java) { stranger.photo(record) }
        }
        assertTrue(rows.data.isNotEmpty())
        assertTrue(rows.data.values.all { it.datasetCode.startsWith("local/demo/") && !it.pendingOps })
        rows.data.entries.removeIf { it.value.datasetCode.contains("/photo/") }
        assertThrows(IllegalStateException::class.java) { reopened.photo(record) }
    }

    @Test
    @DisplayName("AC-DEMO-003 过期、删项、切换身份及不合法输入均不保存，移除照片后无附件")
    fun refused() {
        val drafts = open()
        drafts.refresh(page(), time, expiry)
        val form = drafts.newForm()
        for ((title, detail) in listOf(" " to "", "长".repeat(201) to "", "单" to "长".repeat(4001))) {
            assertThrows(IllegalArgumentException::class.java) { drafts.save(form, title, detail, id, null) }
        }
        assertThrows(IllegalArgumentException::class.java) { WatermarkLocation.Qr("EAM1:USR:fixture") }
        assertThrows(IllegalStateException::class.java) { open(at = expiry).save(form, "单", "", id, null) }
        current = false
        assertThrows(IllegalStateException::class.java) { drafts.save(form, "单", "", id, null) }
        current = true
        drafts.refresh(page(null, listOf(id)), time, expiry)
        assertThrows(IllegalStateException::class.java) { drafts.save(form, "单", "", id, null) }
        assertTrue(drafts.history().isEmpty())
        drafts.refresh(page(), time, expiry)
        val saved = drafts.save(form, "单", "", id, null)
        assertTrue(saved.fileIds.isEmpty())
        assertFalse(saved.payload.containsKey("description"))
        assertEquals(2L, drafts.save(drafts.newForm(), "第二单", "", id, null).seq)
    }

    private class Rows : DemoRows {
        val data = mutableMapOf<Pair<String, String>, DatasetRowEntity>()

        override fun read(code: String) = data.values.filter { it.datasetCode == code }.sortedBy { it.entityId }

        override fun write(rows: List<DatasetRowEntity>) = rows.forEach { data[it.datasetCode to it.entityId] = it }

        override fun clear(code: String) {
            data.entries.removeIf { it.value.datasetCode == code }
        }

        override fun <T> transaction(block: () -> T): T = synchronized(this, block)
    }
}

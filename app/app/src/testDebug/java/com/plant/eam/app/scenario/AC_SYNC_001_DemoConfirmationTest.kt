@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.feature.demo.data.DemoConfirmationRepository
import com.plant.eam.app.feature.demo.data.DemoDrafts
import com.plant.eam.app.feature.demo.data.DemoPhoto
import com.plant.eam.app.feature.demo.data.DemoRows
import com.plant.eam.app.feature.demo.data.UploadStage
import com.plant.eam.app.generated.api.FileUploadControllerApi
import com.plant.eam.app.generated.model.FileInfo
import com.plant.eam.app.generated.model.FileUploadInitRequest
import com.plant.eam.app.generated.model.FileUploadSessionView
import com.plant.eam.app.sync.DownloadedDatasetPage
import com.plant.eam.app.sync.DownloadedDatasetRow
import com.plant.eam.app.sync.MobilePullRequest
import com.plant.eam.app.sync.MobilePullResponse
import com.plant.eam.app.sync.MobileSyncGateway
import com.plant.eam.app.sync.OperationResultStatus
import com.plant.eam.app.sync.SyncOperationJson
import com.plant.eam.app.sync.SyncOperationResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import retrofit2.Response
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@DisplayName("AC-SYNC-001 Q-669 原人原机明确确认上传")
class AC_SYNC_001_DemoConfirmationTest {
    private val time = Instant.parse("2026-12-24T06:51:10.123456789Z")
    private val click = time.plusSeconds(172800)
    private val owner = UUID.randomUUID().toString() + "|fixture-pad"
    private val approver = UUID.randomUUID().toString()
    private val rows = ConfirmationRows()
    private val source = DemoDrafts(rows, owner, Clock.fixed(time, ZoneOffset.UTC)) { true }
    private val page =
        DownloadedDatasetPage(
            "demo.approver",
            listOf(DownloadedDatasetRow(approver, 1, 0, """{"displayName":"模拟审批人"}""")),
            emptyList(),
            null,
            false,
        )
    private var current = true
    private var allowed = true
    private val sent = mutableListOf<SyncOperationJson>()
    private val files = Files()
    private var reply: (String) -> SyncOperationResult = { SyncOperationResult(it, OperationResultStatus.APPLIED, null, null) }

    private val gateway =
        object : MobileSyncGateway {
            override fun pull(request: MobilePullRequest): MobilePullResponse {
                assertEquals(setOf("demo.approver"), request.datasets)
                assertTrue(request.windowed.values.all { it.isEmpty() })
                return MobilePullResponse(
                    click.toString(),
                    "1.0.0",
                    mapOf("demo" to true),
                    if (allowed) setOf("demo:request:create") else emptySet(),
                    null,
                    listOf(page),
                )
            }

            override fun push(operations: List<SyncOperationJson>): List<SyncOperationResult> {
                val op = operations.single()
                sent += op
                return listOf(reply(op.opId))
            }
        }

    private fun open(
        key: String = owner,
        at: Instant = click,
    ) = DemoConfirmationRepository(rows, key, Clock.fixed(at, ZoneOffset.UTC), gateway, files, "1.0.0") { current }

    private fun save(photo: ByteArray? = null) =
        source.run {
            refresh(page, time, time.plusSeconds(60))
            save(newForm(), " 手机示例 ", "测试说明", approver, photo?.let { DemoPhoto.capture(time.minusSeconds(15), it) })
        }

    @Test
    @DisplayName("AC-DEMO-003/007 核对前零上传，分片丢响应补缺，完成和保存各丢一次响应，重启不换号")
    fun resume() {
        val bytes = ByteArray(2 * 1024 * 1024 + 15) { (it % 113).toByte() }
        val record = save(bytes)
        val repo = open()
        repo.access()
        assertEquals(record, repo.drafts.history().single())
        assertArrayEquals(bytes, repo.drafts.photo(record))
        assertNull(repo.progress(record))
        assertEquals(0, files.initialized.size + sent.size)
        files.losePart = 1
        files.loseComplete = true
        assertThrows(IOException::class.java) { repo.send(record, null) }
        val first = repo.progress(record)!!
        assertEquals(setOf(0), first.received)
        assertEquals(UploadStage.PARTS, first.stage)
        assertEquals(Instant.ofEpochMilli(click.toEpochMilli()).toString(), first.confirmedAt)
        assertEquals(click.toEpochMilli(), UUID.fromString(first.confirmationId).mostSignificantBits ushr 16)
        assertEquals(7, UUID.fromString(first.confirmationId).version())
        assertNotEquals(record.opId, first.confirmationId)
        val later = open(at = click.plusSeconds(3))
        assertThrows(IOException::class.java) { later.send(record, first) }
        assertEquals(listOf(0, 1, 2), files.parts)
        assertEquals(UploadStage.COMPLETE, later.progress(record)!!.stage)
        assertTrue(sent.isEmpty())
        reply = { throw IOException() }
        assertThrows(IOException::class.java) { open().send(record, later.progress(record)) }
        assertEquals(UploadStage.PUSH, later.progress(record)!!.stage)
        reply = { SyncOperationResult(it, OperationResultStatus.DUPLICATE, null, null, "APPLIED") }
        assertEquals(UploadStage.SAVED, open().send(record, later.progress(record)).stage)
        val request = files.initialized.distinct().single()
        assertEquals(2, files.initialized.size)
        assertEquals(2, files.completions)
        assertEquals(record.fileIds.single(), request.fileId.toString())
        assertEquals("demo.jpg", request.originalName)
        assertEquals("PHOTO", request.category)
        assertEquals(bytes.size.toLong(), request.totalSize)
        assertEquals(record.sha256, request.expectedSha256)
        assertEquals(2, sent.size)
        val op = sent.distinct().single()
        assertEquals("demo.request.confirm", op.opType)
        assertEquals(first.confirmationId, op.opId)
        assertEquals(first.confirmedAt, op.deviceTime)
        assertEquals(record.entityId, op.entityId)
        assertEquals(record.seq, op.seq)
        assertEquals(record.fileIds, op.fileIds)
        assertEquals(
            mapOf(
                "draft" to record.payload,
                "owner" to JsonPrimitive(owner),
                "localOpId" to JsonPrimitive(record.opId),
                "filledAt" to JsonPrimitive(record.deviceTime),
                "capturedAt" to JsonPrimitive(record.capturedAt),
                "sha256" to JsonPrimitive(record.sha256),
            ),
            op.payload.jsonObject.toMap(),
        )
        assertEquals(record, source.history().single())
    }

    @Test
    @DisplayName("AC-DEMO-010 换班、换机、退出、失权、原照片损坏均不发单或照片")
    fun isolation() {
        val record = save(byteArrayOf(1, 2))
        for (other in listOf(owner + "2", UUID.randomUUID().toString() + "|fixture-pad")) {
            assertTrue(open(other).drafts.history().isEmpty())
            assertThrows(IllegalStateException::class.java) { open(other).send(record, null) }
        }
        current = false
        assertThrows(IllegalStateException::class.java) { open().send(record, null) }
        current = true
        allowed = false
        assertThrows(IllegalStateException::class.java) { open().access() }
        assertThrows(IllegalStateException::class.java) { open().send(record, null) }
        allowed = true
        rows.clear("local/demo/photo/" + record.fileIds.single() + "/" + owner)
        assertThrows(IllegalStateException::class.java) { open().send(record, open().progress(record)) }
        assertEquals(0, files.initialized.size + sent.size)
    }

    @Test
    @DisplayName("AC-DEMO-010 无照核权失败后再次点击仍不得发往服务器")
    fun noPhotoAccessLost() {
        val record = save()
        allowed = false
        repeat(2) {
            assertThrows(IllegalStateException::class.java) { open().send(record, open().progress(record)) }
        }
        assertTrue(sent.isEmpty())
        allowed = true
        val previous = open().progress(record)!!
        val saved = open(at = click.plusSeconds(3)).send(record, previous)
        assertEquals(previous.confirmationId, saved.confirmationId)
        assertEquals(previous.confirmedAt, saved.confirmedAt)
        assertEquals(UploadStage.SAVED, saved.stage)
    }

    @Test
    @DisplayName("AC-SYNC-001 双击只发送一次，过期后的成功不能记账，重新核对沿用原号")
    fun doubleAndLate() {
        val record = save()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        reply = {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            SyncOperationResult(it, OperationResultStatus.APPLIED, null, null)
        }
        val task = FutureTask { runCatching { open().send(record, null) }.isFailure }
        thread { task.run() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertThrows(IllegalStateException::class.java) { open().send(record, null) }
            current = false
        } finally {
            release.countDown()
        }
        assertTrue(task.get(5, TimeUnit.SECONDS))
        current = true
        assertEquals(1, sent.size)
        assertTrue(sent.single().fileIds.isEmpty())
        assertEquals(
            setOf("draft", "owner", "localOpId", "filledAt"),
            sent
                .single()
                .payload.jsonObject.keys,
        )
        val next = open()
        val state = next.progress(record)!!
        assertEquals(UploadStage.PUSH, state.stage)
        assertThrows(IllegalStateException::class.java) { next.send(record, null) }
        assertEquals(UploadStage.SAVED, next.send(record, state).stage)
        assertThrows(IllegalStateException::class.java) { next.send(record, next.progress(record)) }
        assertEquals(2, sent.size)
        assertEquals(sent.first(), sent.last())
    }

    @Test
    @DisplayName("AC-DEMO-007 分片期间退后台或完成编号不符，不能发送草稿")
    fun stopDuringFile() {
        val record = save(byteArrayOf(1))
        files.onPart = { current = false }
        assertThrows(IllegalStateException::class.java) { open().send(record, null) }
        assertEquals(0, files.completions)
        current = true
        files.wrongId = true
        assertThrows(IllegalStateException::class.java) { open().send(record, open().progress(record)) }
        assertEquals(UploadStage.COMPLETE, open().progress(record)!!.stage)
        assertTrue(sent.isEmpty())
    }

    @Test
    @DisplayName("AC-SYNC-001 拒绝转冲突，待核、错号及重复无原终态均不判成功")
    fun receipts() {
        for ((status, original, expected) in listOf(
            Triple(OperationResultStatus.REJECTED, null, UploadStage.CONFLICT),
            Triple(OperationResultStatus.DUPLICATE, "REJECTED", UploadStage.CONFLICT),
            Triple(OperationResultStatus.DUPLICATE, null, UploadStage.REVIEW),
            Triple(OperationResultStatus.PENDING_REVIEW, null, UploadStage.REVIEW),
            Triple(OperationResultStatus.APPLIED, null, UploadStage.REVIEW),
        )) {
            val record = save()
            reply = {
                val id = if (status == OperationResultStatus.APPLIED) record.opId else it
                SyncOperationResult(id, status, null, null, original)
            }
            val result = open().send(record, null)
            assertEquals(expected, result.stage)
            assertEquals(result, open().progress(record))
            if (expected == UploadStage.CONFLICT) assertThrows(IllegalStateException::class.java) { open().send(record, result) }
        }
        assertEquals(5, sent.size)
        assertEquals(5, source.history().size)
    }

    @Test
    @DisplayName("AC-SYNC-001 仅明确 RETRY 退避，重建后仍受下一次重试时点约束")
    fun retry() {
        val record = save()
        reply = { SyncOperationResult(it, OperationResultStatus.RETRY, null, null) }
        val first = open().send(record, null)
        assertEquals(UploadStage.RETRY, first.stage)
        assertEquals(click.toEpochMilli() + 30000L, first.retryAt)
        assertThrows(IllegalStateException::class.java) { open(at = click.plusSeconds(29)).send(record, first) }
        val second = open(at = click.plusSeconds(30)).send(record, first)
        assertEquals(click.toEpochMilli() + 90000L, second.retryAt)
        assertEquals(2, sent.size)
        assertEquals(sent.first(), sent.last())
    }

    private class Files : FileUploadControllerApi {
        val initialized = mutableListOf<FileUploadInitRequest>()
        val parts = mutableListOf<Int>()
        var completions = 0
        var losePart: Int? = null
        var loseComplete = false
        var wrongId = false
        var onPart = {}

        override suspend fun initialize1(fileUploadInitRequest: FileUploadInitRequest): Response<FileUploadSessionView> {
            initialized += fileUploadInitRequest
            return Response.success(FileUploadSessionView(fileUploadInitRequest.fileId, 1024 * 1024, parts.toList()))
        }

        override suspend fun putChunk(
            fileId: UUID,
            number: Int,
            body: ByteArray,
        ): Response<Unit> {
            parts += number
            onPart()
            if (losePart == number) throw IOException()
            return Response.success(Unit)
        }

        override suspend fun complete1(fileId: UUID): Response<FileInfo> {
            completions++
            if (loseComplete && completions == 1) throw IOException()
            return Response.success(FileInfo(if (wrongId) UUID.randomUUID() else fileId))
        }
    }

    internal class ConfirmationRows : DemoRows {
        private val data = mutableMapOf<Pair<String, String>, DatasetRowEntity>()

        override fun read(code: String) = data.values.filter { it.datasetCode == code }.sortedBy { it.entityId }

        override fun write(rows: List<DatasetRowEntity>) = rows.forEach { data[it.datasetCode to it.entityId] = it }

        override fun clear(code: String) {
            data.entries.removeIf { it.value.datasetCode == code }
        }

        override fun <T> transaction(block: () -> T): T = synchronized(this, block)
    }
}

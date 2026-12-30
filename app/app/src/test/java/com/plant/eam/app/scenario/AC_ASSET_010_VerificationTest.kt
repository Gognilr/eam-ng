@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.MutableClock
import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.feature.verify.data.PlateShot
import com.plant.eam.app.feature.verify.data.VerificationAccess
import com.plant.eam.app.feature.verify.data.VerificationRepository
import com.plant.eam.app.feature.verify.data.VerificationRows
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.feature.verify.data.VerificationStore
import com.plant.eam.app.generated.api.FileUploadControllerApi
import com.plant.eam.app.generated.api.VerificationControllerApi
import com.plant.eam.app.generated.model.ActionInfo
import com.plant.eam.app.generated.model.FileInfo
import com.plant.eam.app.generated.model.FileUploadInitRequest
import com.plant.eam.app.generated.model.FileUploadSessionView
import com.plant.eam.app.generated.model.VerificationChoices
import com.plant.eam.app.generated.model.VerificationMobileView
import com.plant.eam.app.generated.model.VerificationMobileView.Result
import com.plant.eam.app.generated.model.VerificationMobileView.Status
import com.plant.eam.app.generated.model.VerificationModelChoice
import com.plant.eam.app.generated.model.VerificationPhoto
import com.plant.eam.app.generated.model.VerificationProposal
import com.plant.eam.app.generated.model.VerificationTarget
import com.plant.eam.app.generated.model.VerificationTargetView
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.sync.MobilePullRequest
import com.plant.eam.app.sync.MobilePullResponse
import com.plant.eam.app.sync.MobileSyncGateway
import com.plant.eam.app.sync.OperationResultStatus
import com.plant.eam.app.sync.SyncOperationJson
import com.plant.eam.app.sync.SyncOperationResult
import com.plant.eam.app.sync.UuidV7Generator
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import retrofit2.Response
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

@DisplayName("AC-ASSET-010 手机只提交现场核对，保留原人原机现场依据和照片")
class AC_ASSET_010_VerificationTest {
    private val time = Instant.parse("2026-12-27T02:03:04.123Z")
    private val clock = MutableClock(time)
    private val owner = UUID.randomUUID().toString() + "|EX-FIXTURE"
    private val eq = "EAM1:EQ:EQ0012345"
    private val actions = listOf(ActionInfo("confirm"), ActionInfo("submit"))
    private var basis =
        VerificationTargetView(
            VerificationTarget(UUID.randomUUID(), 8, UUID.randomUUID(), 3, UUID.randomUUID()),
            OffsetDateTime.parse(time.toString()),
            actions,
            VerificationProposal("模拟泵", serialNo = "X1", useStatus = "IDLE"),
            "EQ0012345",
            "LOC01",
            "T-01",
            OffsetDateTime.parse("2026-11-01T00:00Z"),
        )
    private val modelId = UUID.randomUUID()

    @Test
    fun modelChoiceIsBoundToOriginalInstallation() {
        val form = repo().open(eq, null)
        val choice = repo().models(form, "M02").items.single()
        assertEquals(modelId, choice.id)
        form.validate(Result.MISMATCH, VerificationProposal(modelId = choice.id))
        basis = basis.copy(target = basis.target.copy(installationId = UUID.randomUUID()))
        assertThrows(Exception::class.java) { repo().models(form, "M02") }
        assertTrue(sent.isEmpty())
    }

    private val proposed = VerificationProposal("模拟泵二")
    private val shot = PlateShot.capture(time, ByteArray(1024 * 1024 + 1) { 1 })
    private var active = true
    private var connected = true
    private val calls = mutableListOf<String>()
    private val sent = mutableListOf<SyncOperationJson>()
    private var afterPart: () -> Unit = {}
    private var afterComplete: () -> Unit = {}
    private var mine: VerificationMobileView? = null
    private var reply: (String) -> SyncOperationResult = { SyncOperationResult(it, OperationResultStatus.APPLIED, null, null) }
    private val data = mutableMapOf<Pair<String, String>, DatasetRowEntity>()
    private val rows =
        object : VerificationRows {
            override fun read(code: String) = data.values.filter { it.datasetCode == code }.sortedBy { it.entityId }

            override fun write(rows: List<DatasetRowEntity>) {
                rows.forEach { data[it.datasetCode to it.entityId] = it }
            }

            override fun <T> transaction(block: () -> T): T = block()
        }
    private val api =
        object : VerificationControllerApi {
            override suspend fun assetVerifyModelsList(
                content: String,
                q: String?,
            ): Response<VerificationChoices> {
                assertEquals(eq, content)
                return Response.success(VerificationChoices(basis.target, listOf(VerificationModelChoice(modelId, "M02", "模拟厂")), false))
            }

            override suspend fun assetVerifyTargetGet(content: String): Response<VerificationTargetView> {
                if (!connected) throw IOException()
                return Response.success(basis)
            }

            override suspend fun assetVerifyRecordMine(entityId: UUID): Response<VerificationMobileView> =
                Response.success(checkNotNull(mine))
        }
    private val received = mutableListOf<Int>()
    private val files =
        object : FileUploadControllerApi {
            override suspend fun initialize1(fileUploadInitRequest: FileUploadInitRequest): Response<FileUploadSessionView> {
                calls += "init"
                assertEquals(shot.meta.sha256, fileUploadInitRequest.expectedSha256)
                assertEquals("PHOTO", fileUploadInitRequest.category)
                return Response.success(FileUploadSessionView(fileUploadInitRequest.fileId, 1024 * 1024, received.toList()))
            }

            override suspend fun putChunk(
                fileId: UUID,
                number: Int,
                body: ByteArray,
            ): Response<Unit> {
                calls += "part$number"
                received += number
                afterPart()
                return Response.success(Unit)
            }

            override suspend fun complete1(fileId: UUID): Response<FileInfo> {
                calls += "complete"
                afterComplete()
                return Response.success(FileInfo(fileId, "plate.jpg", "image/jpeg", "PHOTO"))
            }
        }
    private val gateway =
        object : MobileSyncGateway {
            override fun pull(request: MobilePullRequest): MobilePullResponse = error("核对不下载台账")

            override fun push(operations: List<SyncOperationJson>): List<SyncOperationResult> {
                val op = operations.single()
                calls += op.opType
                sent += op
                return listOf(reply(op.opId))
            }
        }

    private fun store(key: String = owner) = VerificationStore(rows, key, clock) { active }

    private fun repo() = VerificationRepository(store(), api, files, gateway, clock) { active }

    @Test
    @DisplayName("AC-ASSET-010 普通手机、失权、模块关闭、异类码和位置冒用实物均不开放")
    fun accessAndTargets() {
        val permissions = setOf("asset:verify:submit", "asset:location:view", "asset:equipment:view")

        fun allowed(
            kind: String,
            mode: TerminalMode,
            enabled: Boolean = true,
            rights: Set<String> = permissions,
        ) = VerificationAccess.allowed(kind, mode, enabled, rights)
        assertFalse(allowed("PHONE", TerminalMode.PERSONAL))
        assertFalse(allowed("EX_PAD", TerminalMode.PERSONAL))
        assertTrue(allowed("EX_PHONE", TerminalMode.PERSONAL))
        assertTrue(allowed("EX_PAD", TerminalMode.SHARED))
        assertFalse(allowed("EX_PAD", TerminalMode.SHARED, false))
        assertFalse(allowed("EX_PAD", TerminalMode.SHARED, rights = permissions - "asset:verify:submit"))
        assertThrows(Exception::class.java) { repo().open("EAM1:PASS:OTHER", null) }
        assertThrows(Exception::class.java) { repo().open("EAM1:LOC:LOC01", null) }
        val form = repo().open(eq, null)
        assertThrows(Exception::class.java) { store().save(form, Result.MATCH, proposed, emptyList(), true) }
        assertThrows(Exception::class.java) { store().save(form, Result.MISMATCH, basis.original, emptyList(), true) }
        assertThrows(Exception::class.java) { store().save(form, Result.EXTRA, proposed, emptyList(), true) }
        basis =
            VerificationTargetView(
                VerificationTarget(locationId = UUID.randomUUID(), locationVersion = 2),
                basis.asOf,
                actions,
                locationCode = "LOC01",
            )
        val location = repo().open("EAM1:LOC:LOC01", null)
        val extra = store().save(location, Result.EXTRA, proposed, emptyList(), true)
        repo().send(extra)
        assertEquals(
            setOf("locationId", "locationVersion"),
            sent
                .single()
                .payload.jsonObject
                .getValue("target")
                .jsonObject.keys,
        )
    }

    @Test
    @DisplayName("AC-ASSET-010 离线原件不入队，确认有照片的草稿和送审是两个独立操作")
    fun confirmThenSubmit() {
        val form = repo().open(eq, "snapshot")
        assertEquals(form, store().resume("snapshot"))
        assertNull(store().resume("changed"))
        assertNull(store(owner + "2").resume("snapshot"))
        val local = store().save(form, Result.MISMATCH, proposed, listOf(shot), false)
        assertThrows(Exception::class.java) { store().save(form, Result.MATCH, null, emptyList(), false) }
        assertTrue(calls.isEmpty())
        assertTrue(store(owner + "2").records().isEmpty())
        assertTrue(store(UUID.randomUUID().toString() + "|EX-FIXTURE").records().isEmpty())
        clock.advance(Duration.ofMinutes(40))
        val uploaded = repo().send(local)
        assertEquals(listOf("init", "part0", "part1", "complete", "asset.verify.confirm"), calls)
        val first = sent.single()
        assertEquals(
            local.filledAt,
            first.payload.jsonObject
                .getValue("filledAt")
                .jsonPrimitive.content,
        )
        assertNotEquals(local.filledAt, first.deviceTime)
        assertEquals(listOf(shot.meta.fileId), first.fileIds)
        assertEquals(clock.millis(), UUID.fromString(first.opId).mostSignificantBits ushr 16)
        val draft =
            VerificationMobileView(
                UuidV7Generator.generate(clock.instant()),
                UUID.fromString(first.entityId),
                4,
                basis.target,
                Result.MISMATCH,
                local.filledAt,
                OffsetDateTime.parse(first.deviceTime),
                Status.DRAFT,
                listOf(VerificationPhoto(UUID.fromString(shot.meta.fileId), shot.meta.capturedAt)),
                listOf(ActionInfo("submit")),
                basis.original,
                proposed,
                UUID.fromString(first.opId),
            )
        mine = draft.copy(confirmationId = UUID.randomUUID())
        assertThrows(Exception::class.java) { repo().inspect(uploaded) }
        mine = draft.copy(availableActions = emptyList())
        assertThrows(Exception::class.java) { repo().send(uploaded, draft) }
        mine = draft.copy(version = 5)
        assertThrows(Exception::class.java) { repo().send(uploaded, draft) }
        mine = draft
        assertEquals(draft, repo().inspect(uploaded).remote)
        assertEquals(1, sent.size)
        clock.advance(Duration.ofSeconds(2))
        val submitted = repo().send(uploaded, draft)
        assertEquals(uploaded.attempt, submitted.confirmation)
        val second = sent.last()
        assertEquals("asset.verify.submit", second.opType)
        assertNotEquals(first.opId, second.opId)
        assertEquals(first.entityId, second.entityId)
        assertEquals(setOf("owner", "draftId", "confirmationId", "version"), second.payload.jsonObject.keys)
        assertEquals(
            "4",
            second.payload.jsonObject
                .getValue("version")
                .jsonPrimitive.content,
        )
        assertTrue(second.fileIds.isEmpty())
        assertThrows(Exception::class.java) { repo().inspect(submitted) }
        mine =
            draft.copy(
                status = Status.PENDING,
                version = 5,
                availableActions = emptyList(),
                submittedAt = OffsetDateTime.parse(second.deviceTime),
            )
        assertEquals(Status.PENDING, repo().inspect(submitted).remote?.status)
        assertThrows(Exception::class.java) { repo().send(uploaded, draft) }
        assertEquals(2, sent.size)
    }

    @Test
    @DisplayName("AC-ASSET-010 填完时断网不创建直接提交，复网后只能确认草稿，按原时原号退避和核对")
    fun disconnectedBeforeClick() {
        val form = repo().open(eq, null)
        connected = false
        val local = repo().prepareDirect(form, Result.MATCH, null, emptyList(), time)
        assertNull(local.attempt)
        assertTrue(calls.isEmpty())
        connected = true
        clock.advance(Duration.ofMinutes(1))
        reply = { SyncOperationResult(it, OperationResultStatus.RETRY, null, null) }
        val wait = repo().send(local)
        assertEquals("asset.verify.confirm", sent.single().opType)
        assertThrows(Exception::class.java) { repo().send(wait) }
        clock.advance(Duration.ofSeconds(30))
        reply = { SyncOperationResult(it, OperationResultStatus.PENDING_REVIEW, null, null) }
        val pending = repo().send(wait)
        assertEquals(VerificationStep.REVIEW, pending.attempt?.step)
        reply = { SyncOperationResult(UUID.randomUUID().toString(), OperationResultStatus.APPLIED, null, null) }
        val wrong = repo().send(pending)
        assertEquals(VerificationStep.REVIEW, wrong.attempt?.step)
        reply = { SyncOperationResult(it, OperationResultStatus.DUPLICATE, null, null, "APPLIED") }
        val applied = repo().send(wrong)
        assertEquals(VerificationStep.APPLIED, applied.attempt?.step)
        assertEquals(1, sent.distinct().size)
        assertThrows(Exception::class.java) { repo().inspect(applied) }
        assertThrows(Exception::class.java) { repo().send(applied) }
    }

    @Test
    @DisplayName("AC-ASSET-010 分片中断、完成丢响应、未知重复均沿原操作恢复，不覆盖拒绝")
    fun originalOnly() {
        val local = store().save(repo().open(eq, null), Result.NOT_FOUND, null, listOf(shot), true)
        afterPart = { active = false }
        assertThrows(Exception::class.java) { repo().send(local) }
        assertEquals(listOf("init", "part0"), calls)
        active = true
        afterPart = {}
        afterComplete = { throw IOException() }
        assertThrows(IOException::class.java) { repo().send(store().records().single()) }
        afterComplete = {}
        reply = { SyncOperationResult(it, OperationResultStatus.DUPLICATE, null, null) }
        val uncertain = repo().send(store().records().single())
        assertEquals(VerificationStep.REVIEW, uncertain.attempt?.step)
        assertEquals(listOf("init", "part0", "init", "part1", "complete", "complete", "asset.verify.submit"), calls)
        assertEquals(
            setOf("owner", "target", "result", "photos"),
            sent
                .single()
                .payload.jsonObject.keys,
        )
        clock.advance(Duration.ofMinutes(1))
        reply = { SyncOperationResult(it, OperationResultStatus.DUPLICATE, null, null, "REJECTED") }
        val rejected = repo().send(uncertain)
        assertEquals(sent.first(), sent.last())
        assertEquals(VerificationStep.REJECTED, rejected.attempt?.step)
        assertThrows(Exception::class.java) { repo().send(rejected) }
    }

    @Test
    @DisplayName("AC-ASSET-010 依据已换、失权、损坏照片及迟到回执均不报成功")
    fun staleOrBroken() {
        val local = store().save(repo().open(eq, null), Result.MATCH, null, listOf(shot), false)
        val original = basis
        basis = basis.copy(target = basis.target.copy(equipmentVersion = 9))
        assertThrows(Exception::class.java) { repo().send(local) }
        basis = original.copy(availableActions = emptyList())
        assertThrows(Exception::class.java) { repo().send(local) }
        assertTrue(calls.isEmpty())
        basis = original
        val chunk = data.entries.first { it.value.datasetCode.contains("/photo/") }
        val saved = chunk.value
        chunk.setValue(saved.copy(rowJson = "AAAA"))
        assertThrows(Exception::class.java) { repo().send(local) }
        assertTrue(calls.isEmpty())
        chunk.setValue(saved)
        reply = {
            active = false
            SyncOperationResult(it, OperationResultStatus.APPLIED, null, null)
        }
        assertThrows(Exception::class.java) { repo().send(local) }
        active = true
        assertEquals(
            VerificationStep.PUSH,
            store()
                .records()
                .single()
                .attempt
                ?.step,
        )
    }
}

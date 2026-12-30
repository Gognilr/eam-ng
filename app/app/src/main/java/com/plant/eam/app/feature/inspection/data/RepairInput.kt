package com.plant.eam.app.feature.inspection.data

import com.plant.eam.app.feature.verify.data.FieldPhotoUpload
import com.plant.eam.app.feature.verify.data.PlateMeta
import com.plant.eam.app.feature.verify.data.VerificationAttempt
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.feature.verify.data.newId
import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.DraftWrite
import com.plant.eam.app.generated.model.ExecutionInput
import com.plant.eam.app.generated.model.FaultReport
import com.plant.eam.app.generated.model.FieldAction
import com.plant.eam.app.generated.model.ReportPhoto
import com.plant.eam.app.network.AppApiBundle
import com.plant.eam.app.network.MobileHttpResponseException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import retrofit2.Response
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

internal const val WORK_VIEW = "maint:wo:view"
internal const val WORK_CREATE = "maint:wo:create"
internal const val WORK_TAKE = "maint:wo:take"
internal const val CASE_VIEW = "maint:case:view"
internal const val WORK_EXECUTE = "maint:wo:execute"
internal const val WORK_LOCAL = "maint:wo:territory"
internal val WORK_RIGHTS = setOf(WORK_VIEW, WORK_CREATE, WORK_TAKE, CASE_VIEW, WORK_EXECUTE, WORK_LOCAL)
internal val executionLabels =
    mapOf(
        "arrive" to "扫码到场",
        "start" to "在线开工",
        "log" to "工作日志",
        "suspend" to "暂停",
        "resume" to "在线恢复",
        "record-completion" to "完工照片和停机区间",
        "complete" to "彻底修复",
        "complete-temporary" to "临时处理并跟踪",
        "feedback" to "属地反馈",
        "accept" to "核对原签认通过",
        "accept-fail" to "核对原签认退回",
        "issue" to "实领",
        "use" to "装用",
        "reverse-use" to "冲正装用",
        "return-stock" to "退库",
        "record-side-materials" to "完工直接领用",
        "record-side-return" to "完工退料",
        "prepare-parts" to "备料",
        "replace-part" to "确认换件",
        "handover" to "交接",
        "outsource" to "外修登记",
        "qc" to "质量记录",
    )

internal fun repairRight(action: String) =
    when (action) {
        "take", "refuse" -> WORK_TAKE
        "feedback" -> WORK_LOCAL
        "accept", "accept-fail" -> WORK_VIEW
        "collect-work", in executionLabels -> WORK_EXECUTE
        else -> WORK_CREATE
    }

@Serializable
internal data class RepairInput(
    val subject: String,
    val action: String,
    val text: String,
    val version: Int? = null,
    val location: String? = null,
    val installation: String? = null,
    val occurred: String? = null,
    val priority: String? = null,
    val phenomenon: String? = null,
    val photos: List<PlateMeta> = emptyList(),
    val localTag: Boolean = false,
    val execution: String? = null,
) {
    override fun toString() = "现场报修原件"
}

@Serializable
internal data class RepairEntry(
    val owner: String,
    val key: String,
    val collected: String,
    val input: RepairInput,
    val attempt: VerificationAttempt?,
    val result: String? = null,
) {
    val pending get() = attempt != null && attempt.step !in setOf(VerificationStep.APPLIED, VerificationStep.REJECTED)

    override fun toString() = "现场报修回执"
}

internal fun repairEntry(
    owner: String,
    input: RepairInput,
    online: Boolean,
    at: Instant,
    seq: Long,
): RepairEntry {
    require(input.subject.isNotBlank())
    if (input.action == "collect-work") {
        require(!online && input.execution == null && input.text.isNotBlank())
    } else if (input.action in executionLabels) {
        require(online && input.execution != null && input.version != null && input.version >= 0)
        UUID.fromString(input.subject)
        val body = Serializer.kotlinxSerializationJson.decodeFromString(ExecutionInput.serializer(), input.execution)
        require(body.version == input.version)
        if (input.photos.isNotEmpty()) {
            require(input.action in setOf("record-completion", "outsource"))
            val photo = input.photos.single()
            require((body.completion?.photoId ?: body.photoId)?.toString() == photo.fileId && body.photoHash == photo.sha256)
        }
    } else if (input.action == "create") {
        require(input.text.isNotBlank())
        if (online) {
            UUID.fromString(input.subject)
            UUID.fromString(checkNotNull(input.location))
            UUID.fromString(checkNotNull(input.installation))
            OffsetDateTime.parse(checkNotNull(input.occurred))
        }
    } else {
        require(input.action in setOf("submit", "take", "refuse") && input.execution == null)
        require(online && input.version != null && input.version >= 0 && input.photos.isEmpty())
        if (input.action == "refuse") require(input.text.isNotBlank())
    }
    val key = newId(at)
    val step = if (input.photos.isEmpty()) VerificationStep.PUSH else VerificationStep.PARTS
    val attempt = if (online) VerificationAttempt(key, at.toString(), seq, step) else null
    return RepairEntry(owner, key, at.toString(), input, attempt)
}

internal class RepairRepository(
    private val ticket: InspectionTicket,
    private val api: AppApiBundle,
    private val store: InspectionStore,
    clock: Clock,
    private val current: () -> Boolean,
) {
    private val identity = InspectionRepository(ticket, api, store, clock, current)
    private val uploader = FieldPhotoUpload(api.files, current)

    private fun <T> call(block: suspend () -> Response<T>): T {
        check(current() && ticket.epoch == null)
        val response = runBlocking { block() }
        check(current())
        if (!response.isSuccessful) throw MobileHttpResponseException.fromResponse(response.code(), "工单", response.errorBody())
        return checkNotNull(response.body())
    }

    fun user(right: String) = identity.identity(false, repair = right).first

    fun list(page: Int) = call { api.maint.maintFieldList(mine = true, page = page) }

    fun detail(id: UUID) = call { api.maint.maintFieldGet(id) }.also { check(it.row?.id == id && it.version != null) }

    fun execution(id: UUID) =
        call { api.maint.maintFieldExecutionView(id) }.also {
            check(it.id == id && it.version != null && it.installationId != null)
        }

    fun target(
        code: String,
        tag: Boolean,
    ) = call { api.maint.maintFieldTarget(code.trim(), tag) }

    fun similar(
        equipment: UUID,
        code: String,
    ) = call { api.maint.maintFieldSimilar(equipment, code) }

    fun photo(
        id: UUID,
        file: UUID,
    ) = call { api.maint.maintFieldPhoto(id, file) }

    fun send(original: RepairEntry): UUID {
        check(original.pending && store.repairs().single { it.key == original.key } == original)
        var entry = original
        val input = original.input
        val right = repairRight(input.action)
        user(right)
        val key = UUID.fromString(original.key)
        val id = UUID.fromString(input.subject)
        var op = checkNotNull(original.attempt)
        while (op.photoIndex < input.photos.size) {
            user(right)
            if (input.action in executionLabels) {
                val currentOrder = execution(id)
                if (currentOrder.version != input.version || currentOrder.id != id) throw InspectionChanged()
            }
            val photo = input.photos[op.photoIndex]
            uploader.upload(op, photo, store.photo(photo), input.photos.size, "repair.jpg") {
                entry = store.updateRepair(entry, it)
                op = it
            }
        }
        check(op.step == VerificationStep.PUSH && op.opId == original.key)
        user(right)
        val receipt =
            try {
                if (input.action == "create") {
                    val report =
                        FaultReport(
                            id,
                            UUID.fromString(checkNotNull(input.location)),
                            UUID.fromString(checkNotNull(input.installation)),
                            OffsetDateTime.parse(input.occurred),
                            input.text,
                        )
                    val photos = input.photos.map { ReportPhoto(UUID.fromString(it.fileId), it.sha256) }
                    call { api.maint.maintFieldDraft(key, DraftWrite(report, photos, input.priority, input.phenomenon)) }
                } else if (input.action in executionLabels) {
                    val body =
                        Serializer.kotlinxSerializationJson.decodeFromString(
                            ExecutionInput.serializer(),
                            checkNotNull(input.execution),
                        )
                    check(body.version == input.version)
                    call { api.maint.maintFieldExecutionWrite(id, input.action, key, body) }
                } else {
                    val action = FieldAction(checkNotNull(input.version), input.text.takeIf { it.isNotBlank() })
                    call { api.maint.maintFieldAct(key, id, input.action, action) }
                }
            } catch (failure: MobileHttpResponseException) {
                if (failure.statusCode in setOf(400, 404, 409, 422)) {
                    store.updateRepair(entry, op.copy(step = VerificationStep.REJECTED))
                }
                throw failure
            }
        val order = checkNotNull(receipt.id)
        check(receipt.appliedVersion != null && (input.action == "create" || order == id))
        if (input.action in executionLabels) check(receipt.appliedVersion == checkNotNull(input.version) + 1)
        user(right)
        store.updateRepair(entry, op.copy(step = VerificationStep.APPLIED), order.toString())
        return order
    }
}

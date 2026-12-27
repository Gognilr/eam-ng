package com.plant.eam.app.feature.inspection.data

import com.plant.eam.app.feature.verify.data.FieldPhotoUpload
import com.plant.eam.app.feature.verify.data.PlateMeta
import com.plant.eam.app.feature.verify.data.VerificationAttempt
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.feature.verify.data.newId
import com.plant.eam.app.generated.model.DraftWrite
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
internal val WORK_RIGHTS = setOf(WORK_VIEW, WORK_CREATE, WORK_TAKE, CASE_VIEW)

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

internal fun repairEntry(owner: String, input: RepairInput, online: Boolean, at: Instant, seq: Long): RepairEntry {
    require(input.subject.isNotBlank() && input.action in setOf("create", "submit", "take", "refuse"))
    if (input.action == "create") {
        require(input.text.isNotBlank())
        if (online) {
            UUID.fromString(input.subject)
            UUID.fromString(checkNotNull(input.location))
            UUID.fromString(checkNotNull(input.installation))
            OffsetDateTime.parse(checkNotNull(input.occurred))
        }
    } else {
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

    fun target(code: String, tag: Boolean) = call { api.maint.maintFieldTarget(code.trim(), tag) }

    fun similar(equipment: UUID, code: String) = call { api.maint.maintFieldSimilar(equipment, code) }

    fun photo(id: UUID, file: UUID) = call { api.maint.maintFieldPhoto(id, file) }

    fun send(original: RepairEntry): UUID {
        check(original.pending && store.repairs().single { it.key == original.key } == original)
        var entry = original
        val input = original.input
        val right = if (input.action in setOf("take", "refuse")) WORK_TAKE else WORK_CREATE
        user(right)
        val key = UUID.fromString(original.key)
        val id = UUID.fromString(input.subject)
        var op = checkNotNull(original.attempt)
        while (op.photoIndex < input.photos.size) {
            val photo = input.photos[op.photoIndex]
            uploader.upload(op, photo, store.photo(photo), input.photos.size, "repair.jpg") {
                entry = store.updateRepair(entry, it)
                op = it
            }
        }
        check(op.step == VerificationStep.PUSH && op.opId == original.key)
        user(right)
        val receipt = try {
            if (input.action == "create") {
                val report = FaultReport(
                    id,
                    UUID.fromString(checkNotNull(input.location)),
                    UUID.fromString(checkNotNull(input.installation)),
                    OffsetDateTime.parse(input.occurred),
                    input.text,
                )
                val photos = input.photos.map { ReportPhoto(UUID.fromString(it.fileId), it.sha256) }
                call { api.maint.maintFieldDraft(key, DraftWrite(report, photos, input.priority, input.phenomenon)) }
            } else {
                val action = FieldAction(checkNotNull(input.version), input.text.takeIf { it.isNotBlank() })
                call { api.maint.maintFieldAct(key, id, input.action, action) }
            }
        } catch (failure: MobileHttpResponseException) {
            if (failure.statusCode in setOf(400, 409, 422)) {
                store.updateRepair(entry, op.copy(step = VerificationStep.REJECTED))
            }
            throw failure
        }
        val order = checkNotNull(receipt.id)
        check(receipt.appliedVersion != null && (input.action == "create" || order == id))
        store.updateRepair(entry, op.copy(step = VerificationStep.APPLIED), order.toString())
        return order
    }
}

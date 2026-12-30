package com.plant.eam.app.feature.inspection.data

import com.plant.eam.app.feature.verify.data.FieldPhotoUpload
import com.plant.eam.app.feature.verify.data.PlateMeta
import com.plant.eam.app.feature.verify.data.VerificationAttempt
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.CareInput
import com.plant.eam.app.generated.model.FieldReading
import com.plant.eam.app.generated.model.HazardDecision
import com.plant.eam.app.generated.model.HazardFieldInput
import com.plant.eam.app.generated.model.HazardReport
import com.plant.eam.app.generated.model.LubeInput
import com.plant.eam.app.generated.model.PmDeferral
import com.plant.eam.app.generated.model.RunEventCreate
import com.plant.eam.app.generated.model.SpecialInput
import com.plant.eam.app.generated.model.SwitchCommand
import com.plant.eam.app.network.AppApiBundle
import com.plant.eam.app.network.MobileHttpResponseException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import retrofit2.Response
import java.time.Clock
import java.util.UUID

internal val governanceActions = setOf("record-temp-measures", "complete", "add-photos", "accept", "accept-fail")
internal const val HAZARD_REPORT = "hazard:hazard:report"
internal const val HAZARD_VIEW = "hazard:hazard:view"
internal const val RUN_RECORD = "asset:run-event:record"
internal const val CARE_RECORD = "inspection:care:record"
internal const val LUBE_EXECUTE = "pm:lube:execute"
internal const val COMPLIANCE_EXECUTE = "specialty:compliance:execute"
internal val FIELD_RIGHTS =
    setOf(COMPLIANCE_EXECUTE, LUBE_EXECUTE, HAZARD_REPORT, HAZARD_VIEW, RUN_RECORD, CARE_RECORD, InspectionAccess.EXECUTE)

@Serializable
internal data class FieldInput(
    val action: String,
    val subject: String,
    val body: String,
    val right: String,
    val photos: List<PlateMeta>,
    val draftKey: String? = null,
) {
    override fun toString() = "现场操作原件"
}

internal inline fun <reified T> fieldInput(
    action: String,
    subject: String,
    body: T,
    right: String,
    photos: List<PlateMeta> = emptyList(),
) = FieldInput(action, subject, Serializer.kotlinxSerializationJson.encodeToString(body), right, photos)

@Serializable
internal data class FieldEntry(
    val owner: String,
    val key: String,
    val collected: String,
    val input: FieldInput,
    val attempt: VerificationAttempt?,
    val result: String? = null,
) {
    val pending get() = attempt != null && attempt.step !in setOf(VerificationStep.APPLIED, VerificationStep.REJECTED)

    override fun toString() = "现场操作回执"
}

internal class FieldRepository(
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
        if (!response.isSuccessful) throw MobileHttpResponseException.fromResponse(response.code(), "现场办理", response.errorBody())
        return checkNotNull(response.body())
    }

    fun user(right: String) = identity.identity(false, field = right).first

    fun ownResponsibility(): Pair<UUID, UUID>? {
        val me = call { api.auth.me() }
        if (me.id != ticket.user || !me.permissions.orEmpty().containsAll(listOf("sys:org:view", "sys:person:view"))) return null
        return (me.orgUnitId ?: return null) to (me.personId ?: return null)
    }

    fun switches() = call { api.inspection.inspectionSwitchWindow() }

    fun special() = call { api.inspection.inspectionMspecialDesk() }

    fun compliance() =
        call { api.inspection.inspectionComplianceTasks() }.also {
            check(it.actor == ticket.user && it.device != null && current())
        }

    fun lubrication() = call { api.inspection.inspectionLubeTasks() }

    fun delay(input: PmDeferral): String {
        user(LUBE_EXECUTE)
        val request = call { api.inspection.inspectionLubeDelay(input) }
        check(request.version != null)
        return "已提交审批 · " + checkNotNull(request.id)
    }

    fun care() = call { api.inspection.inspectionMcareDesk() }

    fun hazards(mine: Boolean) = call { if (mine) api.hazard.hazardMmine() else api.hazard.hazardMhazards() }

    fun visibleEntries(entries: List<FieldEntry>): List<FieldEntry> {
        entries.map { it.input.right }.distinct().forEach { user(it) }
        val readable by lazy {
            hazards(false)
                .reports
                .orEmpty()
                .mapNotNull { it.id?.toString() }
                .toSet()
        }
        val reports by lazy { hazards(true).reports.orEmpty() }
        val mine by lazy { reports.mapNotNull { it.no }.toSet() }
        return entries
            .filter { entry ->
                when {
                    entry.input.action == "hazard" -> entry.result?.substringBefore(" · ")?.let { it in mine } ?: true
                    entry.input.right == HAZARD_REPORT -> reports.any { it.id?.toString() == entry.input.subject }
                    entry.input.right == HAZARD_VIEW -> entry.input.subject in readable
                    else -> true
                }
            }.also { check(current()) }
    }

    fun history(id: UUID) = call { api.hazard.hazardMhistory(id) }.also { check(it.original?.id == id) }

    fun tools() = call { api.hazard.hazardMtools() }

    fun photo(
        id: UUID,
        file: UUID,
    ): ByteArray {
        user(HAZARD_VIEW)
        val image = call { api.hazard.hazardMphoto(id, file) }
        check(image.mimeType?.startsWith("image/") == true)
        val bytes =
            java.util.Base64
                .getDecoder()
                .decode(checkNotNull(image.base64))
        user(HAZARD_VIEW)
        return bytes
    }

    fun machine(code: String) = call { api.fieldRun.fieldrunLookup(code.trim()) }

    fun send(
        original: FieldEntry,
        credential: String? = null,
    ): String {
        check(original.pending && store.fieldEntries().single { it.key == original.key } == original)
        val input = original.input
        user(input.right)
        val key = UUID.fromString(original.key)
        var op = checkNotNull(original.attempt)
        var entry = original
        val codec = Serializer.kotlinxSerializationJson
        val action = input.action
        val request = if (action in governanceActions) codec.decodeFromString<HazardFieldInput>(input.body) else null
        if (request != null) {
            check(input.right == HAZARD_VIEW && request.credential == null)
            check(request.files.map { it.fileId.toString() to it.sha256 } == input.photos.map { it.fileId to it.sha256 })
        }
        if (action == "hazard" || action == "report") {
            val files =
                if (action ==
                    "hazard"
                ) {
                    codec.decodeFromString<HazardReport>(input.body).photos
                } else {
                    codec.decodeFromString<HazardDecision>(input.body).photos
                }
            check(files.map { it.fileId.toString() to it.sha256 } == input.photos.map { it.fileId to it.sha256 })
        }
        while (op.photoIndex < input.photos.size) {
            user(input.right)
            if (request != null) {
                val row = history(UUID.fromString(input.subject)).original
                if (row == null || row.version != request.version || action !in row.availableActions.orEmpty()) throw InspectionChanged()
            }
            val photo = input.photos[op.photoIndex]
            uploader.upload(op, photo, store.photo(photo), input.photos.size, "inspection.jpg") {
                entry = store.updateField(entry, it)
                op = it
            }
        }
        check(op.step == VerificationStep.PUSH && op.opId == original.key)
        user(input.right)
        val result =
            try {
                when (input.action) {
                    "compliance" -> {
                        check(input.right == COMPLIANCE_EXECUTE && input.photos.isEmpty())
                        val actual = codec.decodeFromString<FieldReading>(input.body).copy(operation = key)
                        check(actual.actor == ticket.user)
                        val id = UUID.fromString(input.subject)
                        val receipt = call { api.inspection.inspectionComplianceRecord(id, actual) }
                        check(
                            receipt.id == id && receipt.code == actual.code && checkNotNull(receipt.version) > checkNotNull(actual.version),
                        )
                        user(COMPLIANCE_EXECUTE)
                        "检验原件已收 · " + id + " · 版本 " + receipt.version
                    }

                    "lube" -> {
                        check(input.right == LUBE_EXECUTE)
                        val actual = codec.decodeFromString<LubeInput>(input.body).copy(opId = key)
                        val id = UUID.fromString(input.subject)
                        check(actual.photos.orEmpty() == input.photos.map { UUID.fromString(it.fileId) })
                        val receipt = call { api.inspection.inspectionLubeRecord(id, actual) }
                        check(receipt.task == id && receipt.opId == key && receipt.recordedAt != null)
                        "润滑实耗已回写 · " + checkNotNull(receipt.id)
                    }

                    "switch" -> {
                        val task =
                            call {
                                api.inspection.inspectionSwitchComplete(
                                    UUID.fromString(input.subject),
                                    key,
                                    codec.decodeFromString<SwitchCommand>(input.body),
                                )
                            }
                        check(task.receipt?.operationId == key && task.id.toString() == input.subject)
                        "双机启停已登记 · " + task.receipt?.occurredAt
                    }

                    "run" -> {
                        val event = call { api.fieldRun.fieldrunRecord(key, codec.decodeFromString<RunEventCreate>(input.body)) }
                        check(event.equipmentId.toString() == input.subject)
                        "启停原件 " + event.id
                    }

                    "special" -> {
                        val row =
                            call {
                                api.inspection.inspectionMspecialRecord(
                                    UUID.fromString(input.subject),
                                    key,
                                    codec.decodeFromString<SpecialInput>(input.body),
                                )
                            }
                        "专项原件 " + checkNotNull(row.id)
                    }

                    "care" -> {
                        val row =
                            call {
                                api.inspection.inspectionMcareRecord(
                                    UUID.fromString(input.subject),
                                    key,
                                    codec.decodeFromString<CareInput>(input.body),
                                )
                            }
                        "特护原件 " + checkNotNull(row.id)
                    }

                    else -> {
                        val row =
                            call {
                                if (request != null) {
                                    api.hazard.hazardMgovern(
                                        UUID.fromString(input.subject),
                                        action,
                                        key,
                                        request.copy(credential = credential),
                                    )
                                } else if (input.action == "hazard") {
                                    api.hazard.hazardMreport(key, codec.decodeFromString<HazardReport>(input.body))
                                } else {
                                    api.hazard.hazardMdecide(
                                        UUID.fromString(input.subject),
                                        input.action,
                                        key,
                                        codec.decodeFromString<HazardDecision>(input.body),
                                    )
                                }
                            }
                        check(row.id != null && row.version != null && !row.status.isNullOrBlank())
                        if (action != "hazard") {
                            val version = request?.version ?: codec.decodeFromString<HazardDecision>(input.body).version
                            check(row.id.toString() == input.subject && row.version == version + 1)
                        } else {
                            check(row.version == 0)
                        }
                        checkNotNull(row.no) + if (row.status == "DRAFT") " · 已存原件，待补证或分派核实人" else " · 已收到回执"
                    }
                }
            } catch (failure: MobileHttpResponseException) {
                if (failure.statusCode in setOf(400, 404, 409, 422)) store.updateField(entry, op.copy(step = VerificationStep.REJECTED))
                throw failure
            }
        user(input.right)
        store.updateField(entry, op.copy(step = VerificationStep.APPLIED), result)
        return result
    }
}

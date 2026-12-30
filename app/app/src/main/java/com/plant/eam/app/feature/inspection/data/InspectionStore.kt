package com.plant.eam.app.feature.inspection.data

import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.feature.verify.data.PlateMeta
import com.plant.eam.app.feature.verify.data.PlateShot
import com.plant.eam.app.feature.verify.data.VerificationAttempt
import com.plant.eam.app.feature.verify.data.VerificationRows
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.feature.verify.data.digest
import com.plant.eam.app.feature.verify.data.newId
import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.FieldWindow
import com.plant.eam.app.generated.model.LubeWindow
import com.plant.eam.app.sync.OperationResultStatus
import com.plant.eam.app.sync.SyncOperationJson
import com.plant.eam.app.sync.SyncOperationResult
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.time.Clock
import java.time.Instant
import java.util.Base64

@Serializable
internal data class LocalAnomaly(
    val id: String,
    val owner: String,
    val code: String,
    val location: Boolean,
    val level: String,
    val description: String,
    val photos: List<PlateMeta>,
    val collected: String,
) {
    override fun toString() = "本机异常采集稿"
}

@Serializable
internal data class LocalReading(
    val id: String,
    val owner: String,
    val task: String,
    val plan: Int,
    val version: Int,
    val seq: Int,
    val point: String?,
    val equipment: Map<String, Int>,
    val collected: String,
    val input: FieldCapture,
) {
    override fun toString() = "本机巡检草稿"

    fun matches(
        sheet: RouteSheet,
        stop: RouteStop,
    ) = task == sheet.id && plan == sheet.planVersion && seq == stop.seq && point == stop.point &&
        version == sheet.version && equipment == stop.machines.associate { it.id to it.version }
}

@Serializable
internal data class InspectionEntry(
    val owner: String,
    val entity: String,
    val version: Int,
    val action: String,
    val stop: Int,
    val payload: JsonObject,
    val photos: List<PlateMeta>,
    val attempt: VerificationAttempt,
    val equipment: Map<String, Int>,
    val notice: String = "",
    val dispatched: Boolean = false,
    val referenceCode: String? = null,
) {
    override fun toString() = "巡检原操作"

    val pending get() = attempt.step != VerificationStep.APPLIED && attempt.step != VerificationStep.REJECTED

    fun operation(): SyncOperationJson {
        check(action != BIND && dispatched && attempt.step == VerificationStep.PUSH && attempt.photoIndex == photos.size)
        return SyncOperationJson(attempt.opId, attempt.seq, action, entity, payload, photos.map { it.fileId }, attempt.at)
    }
}

internal fun settleInspection(
    op: VerificationAttempt,
    reply: SyncOperationResult?,
    now: Instant,
): VerificationAttempt {
    check(op.step == VerificationStep.PUSH)
    if (reply == null || reply.opId != op.opId || (reply.status != OperationResultStatus.DUPLICATE && reply.originalStatus != null)) {
        return op.copy(step = VerificationStep.REVIEW)
    }
    return when (reply.status) {
        OperationResultStatus.APPLIED -> {
            op.copy(step = VerificationStep.APPLIED)
        }

        OperationResultStatus.REJECTED -> {
            op.copy(step = VerificationStep.REJECTED)
        }

        OperationResultStatus.PENDING_REVIEW -> {
            op.copy(step = VerificationStep.REVIEW)
        }

        OperationResultStatus.DUPLICATE -> {
            when (reply.originalStatus) {
                "APPLIED" -> op.copy(step = VerificationStep.APPLIED)
                "REJECTED" -> op.copy(step = VerificationStep.REJECTED)
                else -> op.copy(step = VerificationStep.REVIEW)
            }
        }

        OperationResultStatus.RETRY -> {
            val delay = (30_000L shl op.retries.coerceAtMost(6)).coerceAtMost(1_800_000L)
            op.copy(step = VerificationStep.RETRY, retries = op.retries + 1, retryAt = now.toEpochMilli() + delay)
        }
    }
}

// 只接受原操作的下一步。业务回执、分片合并与下一张照片不能相互代替。
internal fun advanceEvidence(
    old: VerificationAttempt,
    next: VerificationAttempt,
    count: Int,
    result: String?,
) {
    check(old.opId == next.opId && old.seq == next.seq && old.at == next.at)
    check(old.photoIndex in 0..count && (next.step == VerificationStep.APPLIED) == !result.isNullOrBlank())
    when (old.step) {
        VerificationStep.PARTS -> {
            check(old.photoIndex < count && next.photoIndex == old.photoIndex)
            check(next.received.containsAll(old.received) && next.step in setOf(VerificationStep.PARTS, VerificationStep.COMPLETE))
        }

        VerificationStep.COMPLETE -> {
            check(next.photoIndex == old.photoIndex + 1 && next.photoIndex <= count && next.received.isEmpty())
            check(next.step == if (next.photoIndex == count) VerificationStep.PUSH else VerificationStep.PARTS)
        }

        VerificationStep.PUSH -> {
            check(old.photoIndex == count && next.photoIndex == count)
            check(next.step == VerificationStep.APPLIED || next.step == VerificationStep.REJECTED)
        }

        else -> {
            error("本机回执已终止或待核对")
        }
    }
}

// SQLCipher 的私有行，附件常驻密文分块。两类原件分区，采集稿没有 P4 操作号和发送路径。
internal class InspectionStore(
    private val rows: VerificationRows,
    private val owner: String,
    private val clock: Clock,
    private val current: () -> Boolean,
) {
    private val root = "local/inspection-field/$owner/"
    private val drafts = root + "draft"
    private val ledger = root + "online"

    private fun guard() = check(current()) { "已离开巡检会话" }

    private fun <T> transaction(block: () -> T): T =
        rows.transaction {
            guard()
            block().also { guard() }
        }

    private fun row(
        code: String,
        key: String,
        data: String,
    ) = DatasetRowEntity(code, key, 1, null, data, clock.instant())

    private fun persist(
        code: String,
        id: String,
        data: String,
    ) {
        rows.write(listOf(row(code, id, digest(data.toByteArray()) + "|" + data)))
    }

    private inline fun <reified T> read(
        code: String,
        validate: (T, String) -> Boolean,
    ): List<T> {
        guard()
        return rows
            .read(code)
            .map {
                val data = it.rowJson.substringAfter('|')
                check(digest(data.toByteArray()) == it.rowJson.substringBefore('|'))
                Json.decodeFromString<T>(data).also { value -> check(validate(value, it.entityId)) }
            }.also { guard() }
    }

    fun entries() =
        read<InspectionEntry>(ledger) { e, id -> e.owner == owner && e.attempt.opId == id }.sortedByDescending { it.attempt.seq }

    fun local() = read<LocalReading>(drafts) { d, id -> d.owner == owner && d.id == id }.sortedByDescending { it.collected }

    private val fieldRows = root + "field-work"

    fun fieldEntries() = read<FieldEntry>(fieldRows) { e, id -> e.owner == owner && e.key == id }.sortedByDescending { it.collected }

    fun saveCompliance(
        epoch: String,
        window: FieldWindow,
    ) {
        val data = Serializer.kotlinxSerializationJson.encodeToString(window)
        transaction { persist(root + "compliance", "current", Json.encodeToString(epoch + "\n" + data)) }
    }

    fun compliance(epoch: String): FieldWindow {
        val data =
            read<String>(root + "compliance") { value, id ->
                id == "current" && value.substringBefore('\n') == epoch
            }.single()
        return Serializer.kotlinxSerializationJson.decodeFromString(data.substringAfter('\n'))
    }

    fun saveLubrication(
        epoch: String,
        window: LubeWindow,
    ) {
        val data = Serializer.kotlinxSerializationJson.encodeToString(window)
        transaction { persist(root + "lube", "current", Json.encodeToString(epoch + "\n" + data)) }
    }

    fun lubrication(epoch: String): LubeWindow {
        val data =
            read<String>(root + "lube") { value, id ->
                id == "current" && value.substringBefore('\n') == epoch
            }.single()
        return Serializer.kotlinxSerializationJson.decodeFromString(data.substringAfter('\n'))
    }

    fun startField(
        input: FieldInput,
        online: Boolean,
    ): FieldEntry {
        val now = clock.instant()
        verify(input.photos, now)
        val record =
            (input.action == "lube" && input.right == LUBE_EXECUTE) ||
                (input.action == "compliance" && input.right == COMPLIANCE_EXECUTE)
        require(online || input.action == "hazard" || record)
        return transaction {
            val prior = fieldEntries()
            check((!online && !record) || prior.none { it.pending && it.input.subject == input.subject && it.input.action == input.action })
            input.draftKey?.let { source ->
                val draft = prior.single { it.key == source && it.owner == owner && it.attempt == null }
                check(online && input.action == "hazard" && draft.input.action == input.action && draft.input.subject == input.subject)
                check(input.photos.containsAll(draft.input.photos))
                val codec = Serializer.kotlinxSerializationJson
                val sourceReport = codec.decodeFromString<com.plant.eam.app.generated.model.HazardReport>(draft.input.body)
                val confirmation = codec.decodeFromString<com.plant.eam.app.generated.model.HazardReport>(input.body)
                check(
                    sourceReport.foundAt == confirmation.foundAt && sourceReport.code == confirmation.code &&
                        sourceReport.location == confirmation.location,
                )
                check(prior.none { it.input.draftKey == source && it.attempt?.step != VerificationStep.REJECTED })
            }
            val key = newId(now)
            val step = if (input.photos.isEmpty()) VerificationStep.PUSH else VerificationStep.PARTS
            val op = if (online || record) VerificationAttempt(key, now.toString(), prior.size + 1L, step) else null
            val entry = FieldEntry(owner, key, now.toString(), input, op)
            persist(fieldRows, key, Json.encodeToString(entry))
            entry
        }
    }

    fun updateField(
        entry: FieldEntry,
        op: VerificationAttempt,
        result: String? = null,
    ): FieldEntry =
        transaction {
            check(entry.pending && entry.owner == owner && fieldEntries().single { it.key == entry.key } == entry)
            val old = checkNotNull(entry.attempt)
            check(op.opId == old.opId && op.at == old.at && op.seq == old.seq && op.photoIndex in old.photoIndex..entry.input.photos.size)
            advanceEvidence(old, op, entry.input.photos.size, result)
            val next = entry.copy(attempt = op, result = result)
            persist(fieldRows, entry.key, Json.encodeToString(next))
            next
        }

    private val repairRows = root + "repair"

    fun repairs() = read<RepairEntry>(repairRows) { e, id -> e.owner == owner && e.key == id }.sortedByDescending { it.collected }

    fun startRepair(
        input: RepairInput,
        online: Boolean,
    ): RepairEntry {
        val at = clock.instant()
        verify(input.photos, at)
        return transaction {
            val prior = repairs()
            check(!online || prior.none { it.pending && it.input.subject == input.subject })
            val value = repairEntry(owner, input, online, at, prior.size.toLong() + 1L)
            persist(repairRows, value.key, Json.encodeToString(value))
            value
        }
    }

    fun updateRepair(
        entry: RepairEntry,
        op: VerificationAttempt,
        result: String? = null,
    ): RepairEntry =
        transaction {
            check(entry.pending && entry.owner == owner && repairs().single { it.key == entry.key } == entry)
            val old = checkNotNull(entry.attempt)
            check(op.opId == old.opId && op.at == old.at && op.seq == old.seq)
            check(op.photoIndex in old.photoIndex..entry.input.photos.size)
            advanceEvidence(old, op, entry.input.photos.size, result)
            val next = entry.copy(attempt = op, result = result)
            persist(repairRows, entry.key, Json.encodeToString(next))
            next
        }

    fun anomalyDrafts() =
        read<LocalAnomaly>(root + "anomaly-draft") { d, id -> d.owner == owner && d.id == id }.sortedByDescending { it.collected }

    fun collectAnomaly(
        code: String,
        location: Boolean,
        level: String,
        description: String,
        photos: List<PlateMeta>,
        at: Instant,
    ): LocalAnomaly {
        check(code.isNotBlank() && description.isNotBlank() && level in setOf("WARN", "ALARM", "URGENT"))
        verify(photos, at)
        val draft = LocalAnomaly(newId(at), owner, code, location, level, description, photos, at.toString())
        return transaction {
            persist(root + "anomaly-draft", draft.id, Json.encodeToString(draft))
            draft
        }
    }

    fun photo(meta: PlateMeta): ByteArray {
        guard()
        val parts =
            rows.read(root + meta.fileId).mapIndexed { index, row ->
                check(row.entityId == index.toString().padStart(8, '0'))
                row.rowJson
            }
        return meta.verified(Base64.getDecoder().decode(parts.joinToString(""))).also { guard() }
    }

    fun retain(shot: PlateShot) =
        transaction {
            val key = root + shot.meta.fileId
            check(rows.read(key).isEmpty())
            val raw = shot.meta.verified(shot.bytes)
            val parts = Base64.getEncoder().encodeToString(raw).chunked(256 * 1024)
            rows.write(parts.mapIndexed { index, part -> row(key, index.toString().padStart(8, '0'), part) })
        }

    private fun verify(
        photos: List<PlateMeta>,
        at: Instant,
    ) {
        check(photos.map { it.fileId }.distinct().size == photos.size)
        photos.forEach {
            check(Instant.parse(it.capturedAt) <= at)
            photo(it)
        }
    }

    fun collect(
        sheet: RouteSheet,
        point: RouteStop,
        capture: FieldCapture,
        at: Instant,
    ): LocalReading {
        verify(capture.photos(), at)
        val draft =
            LocalReading(
                newId(at),
                owner,
                sheet.id,
                sheet.planVersion,
                sheet.version,
                point.seq,
                point.point,
                point.machines.associate { it.id to it.version },
                at.toString(),
                capture,
            )
        return transaction {
            persist(drafts, draft.id, Json.encodeToString(draft))
            draft
        }
    }

    fun freeze(
        entity: String,
        version: Int,
        action: String,
        stop: Int,
        payload: JsonObject,
        photos: List<PlateMeta>,
        equipment: Map<String, Int>,
        at: Instant,
        referenceCode: String? = null,
    ): InspectionEntry {
        verify(photos, at)
        return transaction {
            val previous = entries()
            check(previous.none { it.entity == entity && it.pending })
            val step = if (photos.isEmpty()) VerificationStep.PUSH else VerificationStep.PARTS
            val op = VerificationAttempt(newId(at), at.toString(), (previous.firstOrNull()?.attempt?.seq ?: 0) + 1L, step)
            val entry = InspectionEntry(owner, entity, version, action, stop, payload, photos, op, equipment, referenceCode = referenceCode)
            persist(ledger, op.opId, Json.encodeToString(entry))
            entry
        }
    }

    fun requireCurrent(entry: InspectionEntry) {
        check(entry.pending && entry.owner == owner && entries().single { it.attempt.opId == entry.attempt.opId } == entry)
    }

    fun dispatch(entry: InspectionEntry): InspectionEntry =
        transaction {
            requireCurrent(entry)
            check(entry.attempt.step == VerificationStep.PUSH && entry.attempt.photoIndex == entry.photos.size)
            val ready = entry.copy(dispatched = true)
            persist(ledger, ready.attempt.opId, Json.encodeToString(ready))
            ready
        }

    fun advance(
        entry: InspectionEntry,
        next: VerificationAttempt,
        notice: String = "",
    ): InspectionEntry =
        transaction {
            requireCurrent(entry)
            val old = entry.attempt
            check(old.opId == next.opId && old.seq == next.seq && old.at == next.at)
            check(next.photoIndex in old.photoIndex..entry.photos.size)
            val updated = entry.copy(attempt = next, notice = notice, dispatched = entry.dispatched && next.step != VerificationStep.RETRY)
            persist(ledger, next.opId, Json.encodeToString(updated))
            updated
        }
}

package com.plant.eam.app.feature.verify.data

import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.VerificationMobileView
import com.plant.eam.app.generated.model.VerificationMobileView.Result
import com.plant.eam.app.generated.model.VerificationProposal
import com.plant.eam.app.generated.model.VerificationTargetView
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.concurrent.Callable

internal interface VerificationRows {
    fun read(code: String): List<DatasetRowEntity>

    fun write(rows: List<DatasetRowEntity>)

    fun <T> transaction(block: () -> T): T
}

internal class RoomVerificationRows(
    private val db: EamDatabase,
) : VerificationRows {
    override fun read(code: String) = db.datasetDao().rows(code)

    override fun write(rows: List<DatasetRowEntity>) = db.datasetDao().upsertRows(rows)

    override fun <T> transaction(block: () -> T): T = db.runInTransaction(Callable { block() })
}

@Serializable
private data class CachedForm(
    val owner: String,
    val snapshot: String,
    val form: VerificationForm,
)

// SQLCipher 本机专用行。既不写 dataset_cursor，也不入通用操作和文件队列。
internal class VerificationStore(
    private val rows: VerificationRows,
    private val owner: String,
    private val clock: Clock,
    private val current: () -> Boolean,
) {
    private val json = Serializer.kotlinxSerializationJson
    private val root = "local/verify/$owner/"
    private val pending = root + "records"
    private val cache = root + "basis"

    private fun guard() = check(current()) { "核对会话已变化" }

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

    fun begin(
        raw: String,
        basis: VerificationTargetView,
        snapshot: String?,
    ): VerificationForm =
        transaction {
            val form = VerificationForm(newId(clock.instant()), raw, basis.checked(raw))
            if (snapshot != null && basis.availableActions.offers("confirm")) {
                val saved = CachedForm(owner, snapshot, form)
                rows.write(listOf(row(cache, "current", json.encodeToString(saved))))
            }
            form
        }

    fun invalidate() =
        transaction {
            rows.write(listOf(row(cache, "current", "")))
        }

    fun resume(snapshot: String): VerificationForm? {
        guard()
        val cached =
            rows
                .read(cache)
                .singleOrNull()
                ?.rowJson
                ?.takeIf { it.isNotEmpty() } ?: return null
        val saved = json.decodeFromString<CachedForm>(cached)
        if (saved.owner != owner || saved.snapshot != snapshot ||
            !saved.form.basis.availableActions
                .offers("confirm")
        ) {
            return null
        }
        saved.form.basis.checked(saved.form.raw)
        guard()
        return saved.form
    }

    fun records(): List<VerificationRecord> {
        guard()
        return rows
            .read(pending)
            .map { row ->
                val encoded = row.rowJson.substringAfter('|')
                check(digest(encoded.toByteArray()) == row.rowJson.substringBefore('|')) { "核对原件已损坏" }
                val record = json.decodeFromString<VerificationRecord>(encoded)
                check(record.owner == owner && record.form.entityId == row.entityId)
                record.validate()
                record
            }.sortedByDescending { Instant.parse(it.filledAt) }
            .also { guard() }
    }

    fun requireCurrent(record: VerificationRecord) {
        check(record.owner == owner && records().single { it.form.entityId == record.form.entityId } == record)
    }

    private fun nextSeq() = (records().maxOfOrNull { it.attempt?.seq ?: 0L } ?: 0L) + 1

    private fun persist(record: VerificationRecord): VerificationRecord {
        record.validate()
        val encoded = json.encodeToString(record)
        rows.write(listOf(row(pending, record.form.entityId, digest(encoded.toByteArray()) + "|" + encoded)))
        return record
    }

    fun save(
        form: VerificationForm,
        result: Result,
        proposal: VerificationProposal?,
        shots: List<PlateShot>,
        direct: Boolean,
        filled: Instant = Instant.ofEpochMilli(clock.millis()),
    ): VerificationRecord {
        guard()
        check(form.basis.availableActions.offers(if (direct) "submit" else "confirm"))
        val draft =
            VerificationRecord(
                owner,
                form,
                result,
                proposal,
                shots.map { it.meta },
                filled.toString(),
                if (direct) null else newId(filled),
                null,
            )
        return transaction {
            check(records().none { it.form.entityId == form.entityId })
            val saved = persist(if (direct) start(draft, filled, null) else draft)
            for (shot in shots) {
                val bytes = shot.meta.verified(shot.bytes)
                val code = photoCode(shot.meta)
                check(rows.read(code).isEmpty())
                val chunks =
                    Base64.getEncoder().encodeToString(bytes).chunked(256 * 1024).mapIndexed { index, part ->
                        row(code, index.toString().padStart(8, '0'), part)
                    }
                rows.write(chunks)
            }
            saved
        }
    }

    private fun photoCode(photo: PlateMeta) = root + "photo/" + photo.fileId

    fun photo(photo: PlateMeta): ByteArray {
        guard()
        val encoded =
            rows.read(photoCode(photo)).mapIndexed { index, row ->
                check(row.entityId == index.toString().padStart(8, '0'))
                row.rowJson
            }
        val bytes = photo.verified(Base64.getDecoder().decode(encoded.joinToString("")))
        guard()
        return bytes
    }

    private fun start(
        record: VerificationRecord,
        at: Instant,
        draft: VerificationMobileView?,
    ): VerificationRecord {
        val upload = draft == null && record.photos.isNotEmpty()
        val attempt =
            VerificationAttempt(
                newId(at),
                at.toString(),
                nextSeq(),
                if (upload) VerificationStep.PARTS else VerificationStep.PUSH,
                draft?.id?.toString(),
                draft?.version,
                draft?.confirmationId?.toString(),
                photoIndex = if (upload) 0 else record.photos.size,
            )
        return record.copy(attempt = attempt, confirmation = record.attempt)
    }

    fun startOnline(
        record: VerificationRecord,
        click: Instant,
        draft: VerificationMobileView?,
    ): VerificationRecord =
        transaction {
            requireCurrent(record)
            check(record.localOpId != null)
            if (draft == null) {
                check(record.attempt == null)
            } else {
                val previous = checkNotNull(record.attempt)
                check(record.confirming && previous.step == VerificationStep.APPLIED && click >= Instant.parse(previous.at))
                check(draft.confirmationId?.toString() == previous.opId && draft.availableActions.offers("submit"))
            }
            persist(start(record, click, draft))
        }

    fun checkpoint(
        previous: VerificationRecord,
        next: VerificationAttempt,
    ): VerificationRecord =
        transaction {
            requireCurrent(previous)
            val op = checkNotNull(previous.attempt)
            check(op.step != VerificationStep.REJECTED && op.step != VerificationStep.APPLIED)
            check(op.opId == next.opId && op.at == next.at && op.seq == next.seq)
            check(op.draftId == next.draftId && op.confirmationId == next.confirmationId && op.version == next.version)
            check(next.photoIndex >= op.photoIndex)
            persist(previous.copy(attempt = next))
        }
}

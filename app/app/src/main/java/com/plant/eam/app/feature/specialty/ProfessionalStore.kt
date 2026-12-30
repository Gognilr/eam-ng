package com.plant.eam.app.feature.specialty

import com.plant.eam.app.EamApplication
import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.feature.verify.data.verificationSnapshot
import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.ComplianceTask
import com.plant.eam.app.generated.model.FieldReading
import com.plant.eam.app.generated.model.FieldWindow
import com.plant.eam.app.generated.model.SpecInput
import com.plant.eam.app.generated.model.SpecJob
import com.plant.eam.app.generated.model.SpecReceipt
import com.plant.eam.app.generated.model.SpecWindow
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.app.sync.UuidV7Generator
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.util.UUID
import java.util.concurrent.Callable

internal class ProfessionalStore(
    private val app: EamApplication,
    private val registration: TerminalRegistration,
    private val session: ActiveMobileSession?,
    private val user: UUID,
) {
    private val db by lazy { EamDatabase.get(app) }
    private val dao get() = db.datasetDao()
    private val json = Serializer.kotlinxSerializationJson
    private val owner = "local/professional/$user|" + registration.deviceNo + "|" + registration.keyAlias
    private val offline = app.offlineGuard(user, registration)

    private fun epoch() = app.activeOfflineSnapshot()?.verificationSnapshot(user, app.clock.instant())

    private val bundle by lazy { app.learningApi(requireNotNull(session), registration) }
    private val api get() = bundle.inspection

    private fun key() = UuidV7Generator.generate(app.clock.instant())

    fun active(): Boolean =
        if (session == null) offline() && epoch() != null else session.userId == user && app.canScanAsset(session, registration)

    private fun <T> locked(body: () -> T): T =
        db.runInTransaction(
            Callable {
                check(active())
                body().also { check(active()) }
            },
        )

    private fun read(name: String) =
        dao
            .rows(owner)
            .filter { it.entityId.startsWith("$name/") }
            .sortedBy { it.entityId }
            .joinToString("") { it.rowJson }

    private fun store(
        name: String,
        content: String,
    ) {
        dao
            .rows(owner)
            .map { it.entityId }
            .filter { it.startsWith("$name/") }
            .chunked(500)
            .forEach { dao.deleteRows(owner, it) }
        if (content.isNotEmpty()) {
            dao.upsertRows(
                content.chunked(256 * 1024).mapIndexed { index, piece ->
                    DatasetRowEntity(owner, name + "/" + index.toString().padStart(6, '0'), 1L, null, piece, app.clock.instant())
                },
            )
        }
    }

    suspend fun compliance(): FieldWindow {
        if (session == null) {
            return locked {
                check(read("complianceEpoch") == epoch())
                json.decodeFromString<FieldWindow>(read("compliance")).also { check(it.actor == user) }
            }
        }
        check(active())
        val response = api.inspectionComplianceTasks()
        if (!response.isSuccessful) {
            locked {
                store("complianceEpoch", "")
                store("compliance", "")
            }
            error("合规窗口已失效")
        }
        val page = requireNotNull(response.body())
        check(page.actor == user && page.device != null)
        locked {
            store("complianceEpoch", epoch().orEmpty())
            store("compliance", json.encodeToString(page))
        }
        return page
    }

    fun saveCompliance(
        task: ComplianceTask,
        code: String,
        result: String,
        note: String,
    ) = locked {
        val page = json.decodeFromString<FieldWindow>(read("compliance"))
        val id = requireNotNull(task.id)
        if (session == null) check(read("complianceEpoch") == epoch())
        check(page.actor == user && page.tasks.orEmpty().contains(task) && code == task.code && !note.isBlank())
        check(read("compliance-$id").isEmpty())
        val data =
            FieldReading(
                operation = key(),
                actor = user,
                device = requireNotNull(page.device),
                version = task.version,
                code = code,
                observed = java.time.OffsetDateTime.now(app.clock),
                result = result,
                observation = note.trim(),
            )
        store("compliance-$id", json.encodeToString(data))
    }

    fun openCompliance() =
        locked {
            names("compliance-").map { UUID.fromString(it.removePrefix("compliance-")) }
        }

    fun complianceReceipts() =
        locked {
            names("complianceReceipt-").map { read(it) }
        }

    suspend fun sendCompliance(id: UUID): ComplianceTask {
        val original = locked { read("compliance-$id") }
        val body = json.decodeFromString<FieldReading>(original)
        check(active() && body.actor == user)
        val response = api.inspectionComplianceRecord(id, body)
        if (!response.isSuccessful) {
            if (response.code() in setOf(400, 403, 404, 409, 422)) {
                locked {
                    check(read("compliance-$id") == original)
                    store("complianceRejected-" + body.operation, original)
                    store("complianceReceipt-" + body.operation, body.code + " · 未受理，请复核原操作 " + body.operation)
                    store("complianceEpoch", "")
                    store("compliance-$id", "")
                }
            }
            error("原件待核")
        }
        val result = requireNotNull(response.body())
        check(result.id == id && result.code == body.code && (result.version ?: -1) > requireNotNull(body.version))
        locked {
            check(read("compliance-$id") == original)
            store("complianceOriginal-" + body.operation, original)
            store(
                "complianceReceipt-" + body.operation,
                body.code + " · " + body.observed + " 采集 · " +
                    app.clock.instant() + " 回读 · " + result.status + " · 第 " + result.version + " 版",
            )
            store("compliance-$id", "")
            store("complianceEpoch", "")
        }
        return result
    }

    suspend fun tasks(): SpecWindow {
        if (session == null) {
            return locked {
                check(read("epoch") == epoch())
                json.decodeFromString<SpecWindow>(read("window")).also { check(it.actor == user) }
            }
        }
        check(active())
        val response = api.inspectionProfessionalTasks()
        if (!response.isSuccessful) {
            if (response.code() in setOf(401, 403, 404)) {
                locked {
                    store("epoch", "")
                    store("window", "")
                }
            }
            error("专业任务需重新核对")
        }
        val data = requireNotNull(response.body())
        check(data.actor == user && data.device != null)
        locked {
            store("epoch", epoch().orEmpty())
            store("window", json.encodeToString(data))
        }
        return data
    }

    private fun names(prefix: String) =
        dao
            .rows(owner)
            .map { it.entityId.substringBefore('/') }
            .distinct()
            .filter { it.startsWith(prefix) }

    fun pending(): List<UUID> = locked { names("pending-").map { UUID.fromString(it.removePrefix("pending-")) } }

    data class Recorded(
        val receipt: SpecReceipt,
        val action: String,
        val input: SpecInput,
    )

    fun receipts(): List<Recorded> =
        locked {
            names("receipt-")
                .map { name ->
                    val proof = json.decodeFromString<SpecReceipt>(read(name))
                    val source = read("original-" + proof.operation)
                    val input = json.decodeFromString<SpecInput>(source.substringAfter('|'))
                    check(input.actor == user && input.operation == proof.operation)
                    Recorded(proof, source.substringBefore('|'), input)
                }.sortedByDescending { it.receipt.recorded }
        }

    fun save(
        job: SpecJob,
        action: String,
        input: SpecInput,
    ) = locked {
        val id = requireNotNull(job.id)
        val last = json.decodeFromString<SpecWindow>(read("window"))
        check(last.actor == user && last.device != null && last.tasks.orEmpty().contains(job))
        if (session == null) check(read("epoch") == epoch())
        check(action in job.availableActions.orEmpty() && read("pending-$id").isEmpty())
        val command =
            input.copy(
                actor = user,
                device = last.device,
                code = job.code,
                operation = key(),
                version = job.version,
                observed = java.time.OffsetDateTime.now(app.clock),
            )
        store("pending-$id", action + "|" + json.encodeToString(command))
    }

    suspend fun send(id: UUID): SpecReceipt {
        val original = locked { read("pending-$id") }
        val action = original.substringBefore('|')
        val body = json.decodeFromString<SpecInput>(original.substringAfter('|'))
        check(session != null && body.actor == user)
        val response = api.inspectionProfessionalRecord(id, action, body)
        if (!response.isSuccessful) {
            locked {
                if (response.code() in setOf(400, 404, 409, 422) && read("pending-$id") == original) {
                    store("rejected-" + body.operation, original)
                    store("pending-$id", "")
                }
                if (response.code() in setOf(400, 401, 403, 404, 409, 422)) {
                    store("window", "")
                    store("epoch", "")
                }
            }
            error("原始记录尚未确认")
        }
        val proof = requireNotNull(response.body())
        check(proof.id == id && proof.operation == body.operation && proof.version == requireNotNull(body.version) + 1)
        locked {
            check(read("pending-$id") == original)
            store("original-" + body.operation, original)
            store("receipt-" + body.operation, json.encodeToString(proof))
            store("pending-$id", "")
            store("window", "")
            store("epoch", "")
        }
        return proof
    }

    fun rejected(): List<String> =
        locked {
            names("rejected-").map { it.removePrefix("rejected-") }
        }
}

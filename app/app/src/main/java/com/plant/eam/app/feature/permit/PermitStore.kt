package com.plant.eam.app.feature.permit

import com.plant.eam.app.EamApplication
import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.feature.verify.data.verificationSnapshot
import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.EnergyCommand
import com.plant.eam.app.generated.model.EnergyView
import com.plant.eam.app.generated.model.PermitCommand
import com.plant.eam.app.generated.model.PermitDeskView
import com.plant.eam.app.generated.model.PermitInput
import com.plant.eam.app.generated.model.PermitScan
import com.plant.eam.app.generated.model.PermitView
import com.plant.eam.app.generated.model.ProjectIdentity
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.app.sync.ApiFileUploadUploader
import com.plant.eam.app.sync.InMemoryFileUploadProgressStore
import com.plant.eam.app.sync.UuidV7Generator
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID
import java.util.concurrent.Callable

// 缓存与进度回执按原人、原设备和凭据快照分开。准入证码、照片和笔迹不落入缓存。
internal class PermitStore(
    private val app: EamApplication,
    private val registration: TerminalRegistration,
    private val session: ActiveMobileSession?,
    private val user: UUID,
) {
    private val db by lazy { EamDatabase.get(app) }
    private val dao get() = db.datasetDao()
    private val json = Serializer.kotlinxSerializationJson
    private val owner = "local/permit/$user|" + registration.deviceNo + "|" + registration.keyAlias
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

    fun now(): java.time.OffsetDateTime = app.clock.instant().atOffset(java.time.ZoneOffset.UTC)

    fun next(): UUID = key()

    private fun cache(view: PermitView) =
        locked {
            val f = requireNotNull(view.file)
            val record =
                view.copy(
                    file =
                        f.copy(
                            recipients = emptyList(),
                            history = emptyList(),
                            readings = emptyList(),
                            roster = emptyList(),
                            plan = f.plan?.copy(people = emptyList(), machines = emptyList()),
                        ),
                    qr = null,
                    links = emptyList(),
                    availableActions = view.availableActions.orEmpty().filter { it.action in setOf("gas", "patrol", "stop") },
                )
            store("ticket-" + f.id, json.encodeToString(record))
        }

    suspend fun board(): PermitDeskView {
        if (session == null) {
            return locked {
                check(read("epoch") == epoch())
                json.decodeFromString<PermitDeskView>(read("board"))
            }
        }
        check(active())
        val response = api.inspectionPermitList()
        if (!response.isSuccessful) {
            locked { store("epoch", "") }
            error("请重新核实许可范围")
        }
        val board = requireNotNull(response.body())
        locked {
            if (read("epoch") != epoch()) {
                dao
                    .rows(owner)
                    .map { it.entityId.substringBefore('/') }
                    .distinct()
                    .filter { it.startsWith("ticket-") }
                    .forEach { store(it, "") }
            }
            store("epoch", epoch().orEmpty())
            store("board", json.encodeToString(board))
        }
        return board
    }

    suspend fun detail(id: UUID): PermitView {
        if (session == null) {
            return locked {
                check(epoch() == read("epoch"))
                val rows = json.decodeFromString<PermitDeskView>(read("board")).rows.orEmpty()
                val view = json.decodeFromString<PermitView>(read("ticket-$id"))
                check(rows.any { it.id == id } && view.file?.id == id)
                view
            }
        }
        check(active())
        val result = api.inspectionPermitDetail(id)
        if (!result.isSuccessful) {
            locked { store("ticket-$id", "") }
            error("未取得实时状态")
        }
        return requireNotNull(result.body()).also {
            check(it.file?.id == id)
            cache(it)
        }
    }

    fun saveDraft(
        id: UUID,
        action: String,
        input: PermitInput,
    ) = locked {
        check(action in setOf("patrol", "gas", "stop") && input.image == null && input.ink == null && input.pass == null)
        val name = "pending-$action-$id-" + input.operation
        val payload = json.encodeToString(input)
        check(read(name).let { it.isEmpty() || it == payload })
        store(name, payload)
    }

    fun drafts(
        id: UUID,
        action: String,
    ): List<PermitInput> =
        locked {
            dao
                .rows(owner)
                .map { it.entityId.substringBefore('/') }
                .distinct()
                .filter { it.startsWith("pending-$action-$id-") }
                .map { json.decodeFromString<PermitInput>(read(it)) }
        }

    suspend fun flushStops(): Int {
        if (session == null) return 0
        val pending =
            locked {
                dao
                    .rows(owner)
                    .map { it.entityId.substringBefore('/') }
                    .distinct()
                    .filter { it.startsWith("pending-stop-") }
            }
        var sent = 0
        for (name in pending) {
            val id = UUID.fromString(name.removePrefix("pending-stop-").take(36))
            val input = locked { json.decodeFromString<PermitInput>(read(name)) }
            try {
                submit(id, "stop", PermitCommand(input = input))
                sent++
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                check(active())
            }
        }
        return pending.size - sent
    }

    suspend fun submit(
        id: UUID,
        action: String,
        cmd: PermitCommand,
    ): PermitView {
        check(active() && session != null)
        val input = requireNotNull(cmd.input)
        val result = requireNotNull(api.inspectionPermitAct(id, action, cmd).body())
        check(
            result.file?.id == id &&
                result.file
                    ?.history
                    .orEmpty()
                    .any { it.operation == input.operation && it.action == action },
        )
        locked {
            store("pending-$action-$id-" + input.operation, "")
            store("receipt-" + input.operation, id.toString() + "/" + result.file?.version + "/" + result.asOf)
        }
        cache(result)
        return result
    }

    suspend fun contacts(): List<EnergyView> {
        check(active() && session != null)
        return requireNotNull(api.inspectionEnergyList().body()).also { check(active()) }
    }

    suspend fun energy(
        id: UUID,
        action: String,
        cmd: EnergyCommand,
    ): EnergyView {
        check(active() && session != null)
        val data = requireNotNull(api.inspectionEnergyAct(id, action, cmd).body())
        check(
            active() && data.file?.id == id &&
                data.file
                    ?.log
                    .orEmpty()
                    .any { it.result?.operation == cmd.input?.operation },
        )
        return data
    }

    suspend fun inspect(
        id: UUID,
        scan: PermitScan,
    ): ProjectIdentity {
        check(active() && registration.deviceKind == "EX_PAD")
        val badge = requireNotNull(api.inspectionPermitIdentity(id, scan).body())
        check(badge.person == scan.person && badge.photo != null && active())
        return badge
    }

    fun uploadInk(
        image: UUID,
        ink: UUID,
        png: ByteArray,
        strokes: ByteArray,
    ) {
        check(active() && registration.deviceKind == "EX_PAD")
        val root = File(app.noBackupFilesDir, "permit-ink")
        check(root.mkdirs() || root.isDirectory)
        val uploader = ApiFileUploadUploader(bundle.files, InMemoryFileUploadProgressStore(), root)

        fun upload(
            fileId: UUID,
            bytes: ByteArray,
            category: String,
            suffix: String,
        ) {
            check(active())
            val file = File.createTempFile("ink-", suffix, root)
            try {
                file.writeBytes(bytes)
                uploader.upload(fileId, file, category)
            } finally {
                file.delete()
            }
        }
        upload(image, png, "SIGNATURE", ".png")
        upload(ink, strokes, "SIGNATURE_DATA", ".gz")
    }
}

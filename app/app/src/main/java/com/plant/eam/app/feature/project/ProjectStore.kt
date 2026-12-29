package com.plant.eam.app.feature.project

import com.plant.eam.app.EamApplication
import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.feature.verify.data.verificationSnapshot
import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.ProjectBoard
import com.plant.eam.app.generated.model.ProjectCommand
import com.plant.eam.app.generated.model.ProjectFieldInk
import com.plant.eam.app.generated.model.ProjectIdentity
import com.plant.eam.app.generated.model.ProjectScan
import com.plant.eam.app.generated.model.ProjectSignature
import com.plant.eam.app.generated.model.ProjectView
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

internal data class PendingSignature(val request: ProjectSignature, val png: ByteArray, val strokes: ByteArray)

// 缓存与进度回执按原人、原设备和凭据快照分开。准入证码、照片和笔迹不落入缓存。
internal class ProjectStore(
    private val app: EamApplication,
    private val registration: TerminalRegistration,
    private val session: ActiveMobileSession?,
    private val user: UUID,
) {
    private val db by lazy { EamDatabase.get(app) }
    private val dao get() = db.datasetDao()
    private val json = Serializer.kotlinxSerializationJson
    private val owner = "local/project/$user|" + registration.deviceNo + "|" + registration.keyAlias
    private val offline = app.offlineGuard(user, registration)
    private fun epoch() = app.activeOfflineSnapshot()?.verificationSnapshot(user, app.clock.instant())
    private val bundle by lazy { app.learningApi(requireNotNull(session), registration) }
    private val api get() = bundle.inspection
    private fun key() = UuidV7Generator.generate(app.clock.instant())

    fun active(): Boolean =
        if (session == null) offline() && epoch() != null else session.userId == user && app.canScanAsset(session, registration)

    private fun <T> locked(body: () -> T): T =
        db.runInTransaction(Callable {
            check(active())
            body().also { check(active()) }
        })

    private fun read(name: String) =
        dao.rows(owner).filter { it.entityId.startsWith("$name/") }.sortedBy { it.entityId }.joinToString("") { it.rowJson }

    private fun store(name: String, content: String) {
        dao.rows(owner).map { it.entityId }.filter { it.startsWith("$name/") }.chunked(500).forEach { dao.deleteRows(owner, it) }
        if (content.isNotEmpty()) {
            dao.upsertRows(content.chunked(256 * 1024).mapIndexed { index, piece ->
                DatasetRowEntity(owner, name + "/" + index.toString().padStart(6, '0'), 1L, null, piece, app.clock.instant())
            })
        }
    }

    suspend fun board(): ProjectBoard {
        if (session == null) return locked {
            check(read("epoch") == epoch())
            json.decodeFromString<ProjectBoard>(read("board"))
        }
        val response = api.inspectionProjects()
        if (!response.isSuccessful) {
            if (response.code() in setOf(401, 403, 404)) locked { store("epoch", "") }
            error("未获得项目清单")
        }
        val data = requireNotNull(response.body())
        locked {
            store("epoch", epoch().orEmpty())
            store("board", json.encodeToString(data))
            // 每次拉取后仅保留仍可见且未换版的详情。
            val current = data.rows.orEmpty().map { "view-" + it.id + "-" + it.version }.toSet()
            dao.rows(owner).map { it.entityId.substringBefore('/') }.distinct()
                .filter { it.startsWith("view-") && it !in current }.forEach { store(it, "") }
        }
        return data
    }

    suspend fun detail(id: UUID, version: Int): ProjectView {
        val name = "view-$id-$version"
        if (session == null) return locked {
            check(read("epoch") == epoch())
            json.decodeFromString<ProjectView>(read(name)).also { check(it.file?.id == id && it.file?.version == version) }
        }
        val response = api.inspectionProjectView(id)
        if (!response.isSuccessful) {
            locked { store(name, ""); store("epoch", "") }
            error("项目已变化")
        }
        val view = requireNotNull(response.body())
        check(view.file?.id == id)
        locked { store("view-$id-" + view.file?.version, json.encodeToString(view)) }
        return view
    }

    fun queue(id: UUID, action: String, command: ProjectCommand) = locked {
        check(read("queue-$id").isEmpty())
        val view = json.decodeFromString<ProjectView>(read("view-$id-" + command.version))
        check(action in view.availableActions.orEmpty() && view.file?.id == id)
        store("queue-$id", key().toString() + "|" + action + "|" + json.encodeToString(command))
    }

    fun pending(id: UUID): Boolean = locked { read("queue-$id").isNotEmpty() }

    suspend fun send(id: UUID): ProjectView {
        val original = locked { read("queue-$id") }
        val parts = original.split('|', limit = 3)
        val body = json.decodeFromString<ProjectCommand>(parts[2])
        val response = api.inspectionProjectAction(id, parts[1], UUID.fromString(parts[0]), body)
        if (!response.isSuccessful) {
            if (response.code() in setOf(400, 404, 409, 422)) locked {
                store("rejected-" + parts[0], original)
                store("queue-$id", "")
                store("epoch", "")
            }
            error("原件需复核")
        }
        val result = requireNotNull(response.body())
        check(result.file?.id == id && (result.file?.version ?: -1) > requireNotNull(body.version))
        locked {
            check(read("queue-$id") == original)
            store("receipt-" + parts[0], id.toString() + "|" + result.file?.version)
            store("queue-$id", "")
            store("view-$id-" + result.file?.version, json.encodeToString(result))
        }
        return result
    }

    suspend fun inspect(id: UUID, scan: ProjectScan): ProjectIdentity {
        check(active() && registration.deviceKind == "EX_PAD")
        val badge = requireNotNull(api.inspectionProjectPass(id, scan).body())
        check(badge.person == scan.person && badge.photo != null && active())
        return badge
    }

    fun capture(scan: ProjectScan, badge: ProjectIdentity, version: Int, image: ByteArray, data: ByteArray): PendingSignature {
        val intent = ProjectFieldInk(version, scan.target, scan.person, badge.pass, badge.version, true, key(), key())
        return PendingSignature(ProjectSignature(key(), intent, scan.code), image, data)
    }

    suspend fun sign(id: UUID, pending: PendingSignature): ProjectView {
        check(active() && registration.deviceKind == "EX_PAD")
        val body = pending.request
        val ink = requireNotNull(body.intent)
        val root = File(app.noBackupFilesDir, "project-ink")
        check(root.mkdirs() || root.isDirectory)
        val uploader = ApiFileUploadUploader(bundle.files, InMemoryFileUploadProgressStore(), root)
        fun upload(fileId: UUID, bytes: ByteArray, category: String, suffix: String) {
            check(active())
            val file = File.createTempFile("ink-", suffix, root)
            try {
                file.writeBytes(bytes)
                uploader.upload(fileId, file, category)
            } finally {
                file.delete()
            }
        }
        upload(requireNotNull(ink.image), pending.png, "SIGNATURE", ".png")
        upload(requireNotNull(ink.ink), pending.strokes, "SIGNATURE_DATA", ".gz")
        check(active())
        return requireNotNull(api.inspectionProjectSign(id, body).body()).also {
            check(it.file?.id == id && (it.file?.version ?: -1) > requireNotNull(ink.version) && active())
        }
    }
}

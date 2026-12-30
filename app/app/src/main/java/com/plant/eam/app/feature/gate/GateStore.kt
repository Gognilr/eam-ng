package com.plant.eam.app.feature.gate

import com.plant.eam.app.EamApplication
import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.feature.verify.data.verificationSnapshot
import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.GateWindow
import com.plant.eam.app.generated.model.GateWrite
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalRegistration
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.util.UUID
import java.util.concurrent.Callable

internal fun cacheTime(
    cachedAt: String?,
    online: Boolean,
): String = if (cachedAt == null) "无有效核验缓存" else (if (online) "同步时刻 " else "离线缓存时刻 ") + cachedAt

internal data class GateState(
    val data: GateWindow?,
    val pending: List<GateWrite>,
    val receipts: List<String>,
)

// 缓存、采集原件和回执按原用户、设备登记及密钥别名分开。名单替换不删除未传操作。
internal class GateStore(
    private val app: EamApplication,
    private val registration: TerminalRegistration,
    private val session: ActiveMobileSession?,
    private val user: UUID,
) {
    private val db by lazy { EamDatabase.get(app) }
    private val dao get() = db.datasetDao()
    private val json = Serializer.kotlinxSerializationJson
    private val owner = "local/gate/$user|" + registration.deviceNo + "|" + registration.keyAlias
    private val cache = "$owner/cache"
    private val operations = "$owner/actions"
    private val results = "$owner/results"
    private val offline = app.offlineGuard(user, registration)

    private fun epoch() = app.activeOfflineSnapshot()?.verificationSnapshot(user, app.clock.instant())

    fun active(): Boolean =
        registration.deviceKind in setOf("EX_PAD", "EX_PHONE") &&
            if (session == null) offline() else session.userId == user && app.canScanAsset(session, registration)

    private fun <T> locked(action: () -> T): T =
        db.runInTransaction(
            Callable {
                check(active())
                action().also { check(active()) }
            },
        )

    private fun chunks(
        key: String,
        id: String,
        value: String,
    ) {
        dao.upsertRows(
            value.chunked(256 * 1024).mapIndexed { index, piece ->
                DatasetRowEntity(key, id + "/" + index.toString().padStart(6, '0'), 1L, null, piece, app.clock.instant())
            },
        )
    }

    private fun clear(
        key: String,
        id: String? = null,
    ) {
        dao
            .rows(key)
            .map { it.entityId }
            .filter { id == null || it.startsWith("$id/") }
            .chunked(500)
            .forEach { dao.deleteRows(key, it) }
    }

    fun revoke() = locked { clear(cache) }

    private fun queue(): List<GateWrite> =
        dao
            .rows(operations)
            .groupBy { it.entityId.substringBefore('/') }
            .map { (op, pieces) ->
                json
                    .decodeFromString<GateWrite>(pieces.joinToString("") { it.rowJson })
                    .also { check(it.operationId.toString() == op) }
            }.sortedBy { it.occurredAt }

    private fun snapshot(): GateWindow? {
        val stored = dao.rows(cache).joinToString("") { it.rowJson }
        if (stored.isBlank()) return null
        if (session == null && (epoch() == null || stored.substringBefore('\n') != epoch())) return null
        return json.decodeFromString<GateWindow>(stored.substringAfter('\n'))
    }

    fun state(): GateState =
        locked {
            val data = snapshot() ?: return@locked GateState(null, emptyList(), emptyList())
            GateState(data, queue(), dao.rows(results).takeLast(20).map { it.rowJson })
        }

    fun enqueue(write: GateWrite) =
        locked {
            val latest = requireNotNull(snapshot())
            check(latest.deviceId == write.deviceId && write.deviceId != null)
            check(queue().none { it.code == write.code || it.operationId == write.operationId })
            val pass = latest.badges.orEmpty().singleOrNull { it.code == write.code }
            val material = latest.materials.orEmpty().singleOrNull { it.code == write.code }
            check((pass?.version ?: material?.version) == write.version)
            check(write.direction in (pass?.availableActions ?: material?.availableActions).orEmpty())
            chunks(operations, write.operationId.toString(), json.encodeToString(write))
        }

    suspend fun synchronize(): GateState {
        val online = requireNotNull(session)
        val api = app.learningApi(online, registration).contractor
        check(active())
        val initial = api.mobileContractorGateWindow()
        if (!initial.isSuccessful) {
            if (initial.code() in setOf(401, 403, 404)) revoke()
            error("未获得出入核验权限")
        }
        var fresh = requireNotNull(initial.body())
        val device = requireNotNull(fresh.deviceId)
        var applied = false
        for (write in locked { queue() }) {
            check(active() && write.deviceId == device)
            val response = api.mobileContractorGateRecord(write)
            if (response.code() == java.net.HttpURLConnection.HTTP_UNAUTHORIZED ||
                response.code() == java.net.HttpURLConnection.HTTP_FORBIDDEN
            ) {
                revoke()
                error("权限已变化")
            }
            val result = response.body()
            val confirmed = response.isSuccessful && result?.id != null && result.outcome != null
            if (!confirmed && response.code() !in setOf(400, 404, 409, 422)) error("未取得服务器回执")
            locked {
                val id = write.operationId.toString()
                if (confirmed) {
                    applied = true
                } else {
                    chunks("$owner/rejected", id, json.encodeToString(write))
                }
                clear(operations, id)
                val outcome = if (confirmed) "已记录 " + result?.outcome else "未受理 " + response.code() + "，请复核原单"
                chunks(results, id, write.occurredAt.toString() + " · $outcome · $id")
            }
        }
        if (applied) {
            revoke()
            fresh = requireNotNull(api.mobileContractorGateWindow().body())
        }
        locked {
            check(fresh.deviceId == device && fresh.cachedAt != null)
            clear(cache)
            chunks(cache, "window", (epoch() ?: "online") + "\n" + json.encodeToString(fresh))
        }
        return state()
    }
}

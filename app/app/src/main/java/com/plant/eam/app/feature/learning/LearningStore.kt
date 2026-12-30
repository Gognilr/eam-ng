package com.plant.eam.app.feature.learning

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.plant.eam.app.EamApplication
import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.feature.verify.data.verificationSnapshot
import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.Edition
import com.plant.eam.app.generated.model.Sitting
import com.plant.eam.app.generated.model.Submission
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.security.TerminalRegistration
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import retrofit2.Response
import java.util.UUID
import java.util.concurrent.Callable

private const val MAX_CACHED_ENCODED_LENGTH = 40 * 1024 * 1024

internal fun <T> Response<T>.accepted(): T {
    check(isSuccessful)
    return requireNotNull(body())
}

@Serializable
internal data class ExamDraft(
    val sitting: Sitting,
    val submission: Submission? = null,
    val sealed: Boolean = false,
)

// 仅 SQLCipher 本地行。离线使用必须匹配原人、原机、原凭据快照，下一次联网再核服务器原卷。
internal class LearningStore(
    private val app: EamApplication,
    private val registration: TerminalRegistration,
    private val session: ActiveMobileSession?,
    private val user: UUID,
) {
    private val db by lazy { EamDatabase.get(app) }
    private val json = Serializer.kotlinxSerializationJson
    private val owner = "$user|${registration.deviceNo}|${registration.keyAlias}"
    private val offline = app.offlineGuard(user, registration)

    fun active(): Boolean = if (session == null) offline() else app.canScanAsset(session, registration) && session.userId == user

    private fun snapshot() = app.activeOfflineSnapshot()?.verificationSnapshot(user, app.clock.instant())

    private fun <T> guarded(action: () -> T): T =
        db.runInTransaction(
            Callable {
                check(active())
                action().also { check(active()) }
            },
        )

    private fun put(
        code: String,
        id: String,
        text: String,
    ) = db.datasetDao().upsertRows(listOf(DatasetRowEntity(code, id, 1L, null, text, app.clock.instant())))

    private val queue = "local/learning/answer/$owner"

    fun draft(id: UUID): ExamDraft? =
        guarded {
            db.datasetDao().rows(queue).singleOrNull { it.entityId == id.toString() }?.let { row ->
                if (session == null && row.rowJson.substringBefore('\n') != snapshot()) return@let null
                json.decodeFromString<ExamDraft>(row.rowJson.substringAfter('\n')).also { check(it.sitting.id == id) }
            }
        }

    fun save(draft: ExamDraft) =
        guarded {
            val id = requireNotNull(draft.sitting.id)
            val prior = draft(id)
            if (prior != null) {
                check(prior.sitting == draft.sitting)
                check(!prior.sealed || prior == draft)
            }
            val epoch = snapshot()
            check(session != null || (snapshot() != null && prior != null))
            put(queue, id.toString(), (epoch ?: "online") + "\n" + json.encodeToString(draft))
        }

    // 联机已确认失去原卷权限时保留加密草稿，取消离线打开资格。
    fun restrictOffline(authorized: Set<UUID>) =
        guarded {
            check(session != null)
            db.datasetDao().rows(queue).forEach { row ->
                if (UUID.fromString(row.entityId) !in authorized && !row.rowJson.startsWith("online\n")) {
                    put(queue, row.entityId, "online\n" + row.rowJson.substringAfter('\n'))
                }
            }
        }

    fun discard(id: UUID) =
        guarded {
            check(session != null)
            db.datasetDao().deleteRows(queue, listOf(id.toString()))
        }

    fun pending(): List<ExamDraft> =
        guarded {
            val epoch = snapshot()
            db.datasetDao().rows(queue).mapNotNull { row ->
                if (session == null && (epoch == null || row.rowJson.substringBefore('\n') != epoch)) return@mapNotNull null
                json.decodeFromString<ExamDraft>(row.rowJson.substringAfter('\n')).also { check(it.sitting.id.toString() == row.entityId) }
            }
        }

    fun canCache(): Boolean {
        if (registration.mode != TerminalMode.SHARED || session == null || snapshot() == null) return false
        val network = app.getSystemService(ConnectivityManager::class.java) ?: return false
        return network.getNetworkCapabilities(network.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    // 每个页面仅保留最近一次显式缓存的一版，分段避免超过单行游标上限。
    private fun cache(page: String) = "local/learning/help/$owner/$page"

    fun storeHelp(
        page: String,
        edition: Edition,
        encoded: String,
    ) = guarded {
        check(canCache() && encoded.length <= MAX_CACHED_ENCODED_LENGTH)
        val code = cache(page)
        val dao = db.datasetDao()
        val prior = dao.rows(code)
        if (prior.isNotEmpty()) dao.deleteRows(code, prior.map { it.entityId })
        put(code, "0", requireNotNull(snapshot()) + "\n" + json.encodeToString(edition))
        encoded.chunked(256 * 1024).forEachIndexed { i, piece -> put(code, "1" + i.toString().padStart(4, '0'), piece) }
    }

    fun cached(page: String): Pair<Edition, String>? =
        guarded {
            val epoch = snapshot() ?: return@guarded null
            val rows = db.datasetDao().rows(cache(page))
            val first = rows.firstOrNull()?.rowJson ?: return@guarded null
            if (first.substringBefore('\n') != epoch) return@guarded null
            json.decodeFromString<Edition>(first.substringAfter('\n')) to rows.drop(1).joinToString("") { it.rowJson }
        }
}

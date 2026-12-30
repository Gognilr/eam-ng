package com.plant.eam.app.feature.inspection.data

import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.sync.DownloadedDatasetPage
import com.plant.eam.app.sync.DownloadedDatasetRow
import com.plant.eam.app.sync.LocalVersion
import com.plant.eam.app.sync.MobilePullRequest
import com.plant.eam.app.sync.MobilePullResponse
import com.plant.eam.app.sync.MobileSyncGateway
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Clock
import java.util.UUID
import java.util.concurrent.Callable

private const val TASKS = "insp.task"
private const val ROUTES = "insp.route"
private const val CHECKS = "insp.equip-item"
private const val VALUES = "insp.last-value"
private const val OPEN = "insp.anomaly-open"
private const val SPECIAL = "insp.special-subtask"
private const val HAZARDS = "hazard.my-tasks"
private val ordinary = setOf(TASKS, ROUTES, CHECKS, VALUES, OPEN)
private val codes = ordinary + setOf(SPECIAL, HAZARDS)
private const val PAGE_LIMIT = 1000
private const val PAGE_GUARD = 100_000

// 巡检版本是内容摘要，不能比较大小。只有隐患版本来自递增的单据版本。
internal fun acceptFieldPage(
    prior: DownloadedDatasetRow?,
    next: DownloadedDatasetRow,
    withdrawn: Boolean,
    documentVersion: Boolean = true,
) {
    check(!withdrawn && next.version >= 0 && (next.syncSeq ?: -1L) >= 0)
    if (prior != null) {
        check(prior.id == next.id && checkNotNull(next.syncSeq) >= (prior.syncSeq ?: 0L))
        check(!documentVersion || next.version >= prior.version)
        check(next.version != prior.version || next.json == prior.json)
    }
}

internal interface InspectionRows {
    fun read(): Map<String, List<DownloadedDatasetRow>>

    fun replace(next: Map<String, List<DownloadedDatasetRow>>)
}

// 复用 SQLCipher 的私有行。绝不写通用 dataset_cursor，避免下一位用户携带原人的任务编号。
internal class RoomInspectionRows(
    private val db: EamDatabase,
    owner: String,
    private val clock: Clock,
    private val current: () -> Boolean,
) : InspectionRows {
    private val prefix = "local/inspection/$owner/"
    private val dao = db.datasetDao()

    private fun <T> transaction(block: () -> T): T =
        db.runInTransaction(
            Callable {
                check(current()) { "巡检同步会话已变化" }
                block().also { check(current()) { "巡检同步会话已变化" } }
            },
        )

    override fun read() =
        transaction {
            codes.associateWith { code ->
                dao.rows(prefix + code).map { DownloadedDatasetRow(it.entityId, it.version, it.syncSeq, it.rowJson) }
            }
        }

    // 离线登录只续本人最近一次完整下载。只要窗口发生替换，旧凭据就不能再打开它。
    fun authorizeSnapshot(
        epoch: String,
        rights: Set<String> = emptySet(),
    ) = transaction {
        val value = (listOf(epoch) + rights.sorted()).joinToString("\n")
        dao.upsertRows(listOf(DatasetRowEntity(prefix + "access", "epoch", 1, null, value, clock.instant())))
    }

    fun snapshotRights(epoch: String): Set<String> =
        transaction {
            val lines =
                dao
                    .rows(prefix + "access")
                    .singleOrNull()
                    ?.rowJson
                    ?.lines()
                    .orEmpty()
            if (epoch.isEmpty() || lines.firstOrNull() != epoch) return@transaction emptySet()
            // 旧快照只曾给已下发任务的执行人，不从中推导任何异常权限。
            if (lines.size == 1) setOf(InspectionAccess.EXECUTE) else lines.drop(1).toSet()
        }

    fun hasSnapshot(epoch: String): Boolean = InspectionAccess.EXECUTE in snapshotRights(epoch)

    override fun replace(next: Map<String, List<DownloadedDatasetRow>>) {
        transaction {
            val at = clock.instant()
            dao.deleteRows(prefix + "access", listOf("epoch"))
            for (code in codes) {
                val key = prefix + code
                val previous = dao.versions(key).associate { it.entityId to it.version }
                val rows = next[code].orEmpty().associateBy { it.id }
                (previous.keys - rows.keys).chunked(DELETE_BATCH).forEach { dao.deleteRows(key, it) }
                val changes =
                    rows.values.filter { previous[it.id] != it.version }.map {
                        DatasetRowEntity(key, it.id, it.version, it.syncSeq, it.json, at)
                    }
                if (changes.isNotEmpty()) dao.upsertRows(changes)
            }
        }
    }

    private companion object {
        const val DELETE_BATCH = 500
    }
}

// 现场页仍须回读 execution 的实时可办动作。此处不生成提交、补签或操作证明。
internal class InspectionPacket(
    val task: JsonObject,
    val route: JsonObject?,
    val checks: JsonObject?,
    val lastValues: JsonObject?,
    val anomalies: JsonObject? = null,
) {
    override fun toString() = "巡检现场资料"
}

internal fun inspectionPackets(rows: Map<String, List<DownloadedDatasetRow>>): List<InspectionPacket> {
    try {
        val fields =
            ordinary.associateWith { code ->
                rows[code].orEmpty().associate { row ->
                    val body = Json.parseToJsonElement(row.json).jsonObject
                    check(body.getValue("taskId").jsonPrimitive.content == row.id)
                    check(body.getValue("planVersion").jsonPrimitive.int >= 0 && body.getValue("taskVersion").jsonPrimitive.int >= 0)
                    row.id to body
                }
            }
        val tasks = fields.getValue(TASKS)
        val materials = tasks.filterValues { it.getValue("hasMaterials").jsonPrimitive.boolean }.keys
        check(fields.getValue(ROUTES).keys == materials && fields.getValue(CHECKS).keys == materials)
        check(materials.containsAll(fields.getValue(VALUES).keys))
        check(materials.containsAll(fields.getValue(OPEN).keys))
        return tasks.filterValues { it["targetKind"]?.jsonPrimitive?.content != "SWITCH" }.map { (id, task) ->
            fun part(code: String): JsonObject? =
                fields.getValue(code)[id]?.also {
                    check(it["taskVersion"] == task["taskVersion"] && it["planVersion"] == task["planVersion"])
                }
            InspectionPacket(task, part(ROUTES), part(CHECKS), part(VALUES), part(OPEN))
        }
    } catch (_: RuntimeException) {
        // 解码异常可能包含原始 JSON 和现场标签，不能将其显示或写入日志。
        throw IllegalStateException("巡检资料缺失或版本不一致，请重新同步")
    }
}

/** Q-212 续页时按首包实际下发集合一起比对。某一集已收齐后仍可能因下一页换岗、撤回或开窗而变化。 */
internal class InspectionWindow(
    private val gateway: MobileSyncGateway,
    private val rows: InspectionRows?,
    private val current: () -> Boolean,
) : MobileSyncGateway by gateway {
    var delivered = false
        private set

    private fun guard() = check(current()) { "巡检同步会话已变化" }

    override fun pull(request: MobilePullRequest): MobilePullResponse {
        val clean = request.copy(incremental = request.incremental - codes, windowed = request.windowed - codes)
        if (rows == null || request.datasets != null) {
            check(request.datasets.orEmpty().none { it in codes }) { "巡检窗口须随本人登录同步" }
            return gateway.pull(clean).withoutInspection()
        }
        return synchronized(lock) {
            guard()
            delivered = false
            val held = rows.read()
            val local = codes.associateWith { code -> held[code].orEmpty().associateBy { it.id }.toMutableMap() }

            fun versions(selected: Set<String>) =
                local.filterKeys { it in selected }.mapValues { (_, items) ->
                    items.values.sortedBy { it.id }.map { LocalVersion(it.id, it.version) }
                }
            guard()
            val first = gateway.pull(clean.copy(windowed = clean.windowed + versions(codes).filterValues { it.isNotEmpty() }))
            val withdrawn = codes.associateWith { mutableSetOf<String>() }
            val selected =
                first.datasets
                    .map { it.code }
                    .toSet()
                    .intersect(codes)
            val execute = first.modules["inspection"] == true && InspectionAccess.EXECUTE in first.permissions
            val verify = first.modules["hazard"] == true && HAZARD_VIEW in first.permissions
            var response = first
            var count = 0
            while (true) {
                guard()
                val pages = response.datasets.filter { it.code in codes }
                if (!execute && !verify) {
                    rows.replace(emptyMap())
                    break
                }
                check(pages.size == selected.size && pages.map { it.code }.toSet() == selected) { "现场窗口未收齐" }
                check(!execute || selected.containsAll(ordinary)) { "巡检窗口未收齐" }
                check(!verify || HAZARDS in selected) { "核实窗口未收齐" }
                if (first.permissions.intersect(ANOMALY_RIGHTS + WORK_RIGHTS + FIELD_RIGHTS) !=
                    response.permissions.intersect(ANOMALY_RIGHTS + WORK_RIGHTS + FIELD_RIGHTS) ||
                    first.modules != response.modules ||
                    InspectionAccess.canRecordRun(first.permissions.toSet()) != InspectionAccess.canRecordRun(response.permissions.toSet())
                ) {
                    rows.replace(emptyMap())
                    error("巡检同步期间异常权限已变化")
                }
                check(response.sharedSessionIdleSeconds == first.sharedSessionIdleSeconds) { "巡检同步期间终端空闲策略已变化" }
                pages.forEach { page -> applyPage(page, local.getValue(page.code), withdrawn.getValue(page.code)) }
                if (pages.none { it.hasMore }) {
                    if (ANOMALY_VIEW !in response.permissions) local.getValue(OPEN).clear()
                    val next =
                        local
                            .filterKeys { it in selected && if (it == HAZARDS) verify else execute }
                            .mapValues { it.value.values.toList() }
                    for ((code, key) in mapOf(SPECIAL to "subtaskId", HAZARDS to "hazardId")) {
                        for (row in next[code].orEmpty()) {
                            val item = Json.parseToJsonElement(row.json).jsonObject
                            if (code == HAZARDS) {
                                check(
                                    item
                                        .getValue("version")
                                        .jsonPrimitive.int
                                        .toLong() == row.version,
                                )
                            }
                            check(item.getValue(key).jsonPrimitive.content == row.id && item.getValue("version").jsonPrimitive.int >= 0)
                        }
                    }
                    inspectionPackets(next)
                    guard()
                    rows.replace(next)
                    guard()
                    delivered = execute
                    break
                }
                check(++count < PAGE_GUARD) { "巡检分页超过保护上限" }
                guard()
                response = gateway.pull(MobilePullRequest(request.appVersion, emptyMap(), versions(selected), selected))
            }
            first.withoutInspection()
        }
    }

    private fun applyPage(
        page: DownloadedDatasetPage,
        local: MutableMap<String, DownloadedDatasetRow>,
        withdrawn: MutableSet<String>,
    ) {
        check(page.cursor == null && page.rows.size + page.deletes.size <= PAGE_LIMIT) { "巡检分页无效" }
        val seen = mutableSetOf<String>()
        var advanced = false
        for (id in page.deletes) {
            check(seen.add(id)) { "巡检撤回编号重复" }
            withdrawn.add(id)
            if (local.remove(id) != null) advanced = true
        }
        for (row in page.rows) {
            check(seen.add(row.id) && row.version >= 0 && (row.syncSeq ?: -1L) >= 0) { "巡检行版本或编号无效" }
            check(runCatching { UUID.fromString(row.id).toString() == row.id }.getOrDefault(false)) { "巡检编号无效" }
            acceptFieldPage(local[row.id], row, row.id in withdrawn, page.code == HAZARDS)
            val old = local.put(row.id, row)
            if (old?.version != row.version) advanced = true
        }
        check(!page.hasMore || advanced) { "巡检分页未推进" }
    }

    private fun MobilePullResponse.withoutInspection() = copy(datasets = datasets.filterNot { it.code in codes })

    private companion object {
        val lock = Any()
    }
}

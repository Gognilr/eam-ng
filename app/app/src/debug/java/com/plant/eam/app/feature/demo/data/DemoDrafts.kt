package com.plant.eam.app.feature.demo.data

import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.sync.DownloadedDatasetPage
import com.plant.eam.app.sync.LocalVersion
import com.plant.eam.app.sync.UuidV7Generator
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.Callable

internal interface DemoRows {
    fun read(code: String): List<DatasetRowEntity>

    fun write(rows: List<DatasetRowEntity>)

    fun clear(code: String)

    fun <T> transaction(block: () -> T): T
}

// 不产生 dataset_cursor。通用下载、操作队列及文件队列都不枚举这些本机行。
internal class RoomDemoRows(
    private val db: EamDatabase,
) : DemoRows {
    private val dao = db.datasetDao()

    override fun read(code: String) = dao.rows(code)

    override fun write(rows: List<DatasetRowEntity>) = dao.upsertRows(rows)

    override fun clear(code: String) {
        dao
            .versions(code)
            .map { it.entityId }
            .chunked(500)
            .forEach { dao.deleteRows(code, it) }
    }

    override fun <T> transaction(block: () -> T): T = db.runInTransaction(Callable { block() })
}

@Serializable
internal data class DemoOption(
    val id: String,
    val version: Long,
    val name: String,
    val until: String,
)

@Serializable
internal data class DemoRecord(
    val owner: String,
    val opId: String,
    val seq: Long,
    val opType: String,
    val entityId: String,
    val payload: JsonObject,
    val fileIds: List<String>,
    val deviceTime: String,
    val approverName: String,
    val capturedAt: String?,
    val sha256: String?,
    val totalSize: Int?,
)

internal class DemoPhoto private constructor(
    val fileId: String,
    val capturedAt: Instant,
    val jpeg: ByteArray,
    val sha256: String,
) {
    companion object {
        fun capture(
            at: Instant,
            bytes: ByteArray,
        ): DemoPhoto {
            require(bytes.isNotEmpty())
            return DemoPhoto(UuidV7Generator.generate(at).toString(), at, bytes, digest(bytes))
        }

        fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

internal class DemoDrafts(
    private val rows: DemoRows,
    private val owner: String,
    private val clock: Clock,
    private val current: () -> Boolean,
) {
    private val optionsCode = "local/demo/options/$owner"
    private val draftsCode = "local/demo/drafts/$owner"

    private fun checkOwner() = check(current()) { "登录已变化，请重新进入" }

    private fun stored() = rows.read(optionsCode).map { Json.decodeFromString<DemoOption>(it.rowJson) }

    fun versions(): List<LocalVersion> {
        checkOwner()
        return stored().map { LocalVersion(it.id, it.version) }
    }

    fun invalidateOptions() =
        rows.transaction {
            checkOwner()
            rows.clear(optionsCode)
        }

    // P5 §4.1 先撤下旧窗口。只有全部页可用且仍为原会话时才一次发布。
    fun refresh(
        first: DownloadedDatasetPage?,
        serverTime: Instant,
        until: Instant?,
        next: (List<LocalVersion>) -> DownloadedDatasetPage? = { null },
    ) {
        val window =
            rows.transaction {
                checkOwner()
                stored().associateBy { it.id }.toMutableMap().also { rows.clear(optionsCode) }
            }
        if (until == null || until <= serverTime) return
        var page = first ?: return
        val touched = mutableSetOf<String>()
        while (true) {
            checkOwner()
            if (page.code != "demo.approver" || page.cursor != null || page.rows.size + page.deletes.size > 1000) return
            for (id in page.deletes) {
                if (!touched.add(id) || window.remove(id) == null) return
            }
            for (row in page.rows) {
                if (!touched.add(row.id) || row.version < 0 || row.syncSeq != 0L) return
                if (runCatching { UUID.fromString(row.id).toString() }.getOrNull() != row.id) return
                val fields = runCatching { Json.parseToJsonElement(row.json).jsonObject }.getOrNull() ?: return
                val name = fields["displayName"] as? JsonPrimitive ?: return
                if (fields.size != 1 || !name.isString || name.content.isBlank()) return
                window[row.id] = DemoOption(row.id, row.version, name.content, until.toString())
            }
            if (!page.hasMore) break
            if (page.rows.isEmpty() && page.deletes.isEmpty()) return
            page = next(window.values.map { LocalVersion(it.id, it.version) }) ?: return
        }
        rows.transaction {
            checkOwner()
            rows.write(
                window.values.map {
                    DatasetRowEntity(
                        optionsCode,
                        it.id,
                        it.version,
                        null,
                        Json.encodeToString(it.copy(until = until.toString())),
                        serverTime,
                    )
                },
            )
            checkOwner()
        }
    }

    fun options(): List<DemoOption> {
        checkOwner()
        val now = clock.instant()
        return rows.read(optionsCode).mapNotNull { row ->
            val option = Json.decodeFromString<DemoOption>(row.rowJson)
            option.takeIf { now >= row.localUpdatedAt && now < Instant.parse(it.until) }
        }
    }

    fun newForm(): String {
        checkOwner()
        return UuidV7Generator.generate(clock.instant()).toString()
    }

    fun history(): List<DemoRecord> {
        checkOwner()
        return rows
            .read(draftsCode)
            .map {
                Json.decodeFromString<DemoRecord>(it.rowJson).also { record ->
                    check(record.owner == owner && record.entityId == it.entityId)
                }
            }.sortedByDescending { it.seq }
    }

    fun save(
        entityId: String,
        title: String,
        description: String,
        approver: String,
        photo: DemoPhoto?,
    ): DemoRecord {
        require(UUID.fromString(entityId).version() == 7)
        require(title.isNotBlank() && title.length <= TITLE_LIMIT && description.length <= DESCRIPTION_LIMIT)
        val now = clock.instant()
        val payload =
            buildJsonObject {
                put("title", title)
                if (description.isNotEmpty()) put("description", description)
                put("approverUserId", approver)
            }
        val chunks =
            photo
                ?.let {
                    check(it.capturedAt <= now && DemoPhoto.digest(it.jpeg) == it.sha256)
                    // 给 CursorWindow 留出空间，编码后按字符切块，读回按固定宽度序号拼接。
                    Base64.getEncoder().encodeToString(it.jpeg).chunked(256 * 1024).mapIndexed { index, part ->
                        DatasetRowEntity(photoCode(it.fileId), index.toString().padStart(8, '0'), 1, null, part, now)
                    }
                }.orEmpty()
        return rows.transaction {
            val chosen = checkNotNull(options().singleOrNull { it.id == approver }) { "请联网更新审批人" }
            val existing = history()
            check(existing.none { it.entityId == entityId }) { "已保存在本机" }
            val record =
                DemoRecord(
                    owner,
                    UuidV7Generator.generate(now).toString(),
                    (existing.firstOrNull()?.seq ?: 0L) + 1,
                    "demo.request.create",
                    entityId,
                    payload,
                    listOfNotNull(photo?.fileId),
                    now.toString(),
                    chosen.name,
                    photo?.capturedAt?.toString(),
                    photo?.sha256,
                    photo?.jpeg?.size,
                )
            rows.write(chunks + DatasetRowEntity(draftsCode, entityId, 1, null, Json.encodeToString(record), now))
            checkOwner()
            record
        }
    }

    private fun photoCode(id: String) = "local/demo/photo/$id/$owner"

    fun photo(record: DemoRecord): ByteArray {
        checkOwner()
        check(record.owner == owner)
        val encoded = rows.read(photoCode(record.fileIds.single())).joinToString("") { it.rowJson }
        val bytes = Base64.getDecoder().decode(encoded)
        check(bytes.size == record.totalSize && DemoPhoto.digest(bytes) == record.sha256) { "照片不完整" }
        checkOwner()
        return bytes
    }

    companion object {
        const val TITLE_LIMIT = 200
        const val DESCRIPTION_LIMIT = 4000
    }
}

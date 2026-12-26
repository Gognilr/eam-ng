package com.plant.eam.app.sync

import com.plant.eam.app.security.OfflineCredential
import com.plant.eam.app.security.TerminalMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import java.time.OffsetDateTime
import java.util.UUID

data class LocalVersion(
    val id: String,
    val version: Long,
)

data class MobilePullRequest(
    val appVersion: String,
    val incremental: Map<String, Long>,
    val windowed: Map<String, List<LocalVersion>>,
    val datasets: Set<String>? = null,
)

data class DownloadedDatasetRow(
    val id: String,
    val version: Long,
    val syncSeq: Long?,
    val json: String,
)

data class DownloadedDatasetPage(
    val code: String,
    val rows: List<DownloadedDatasetRow>,
    val deletes: List<String>,
    val cursor: Long?,
    val hasMore: Boolean,
)

data class MobilePullResponse(
    val serverTime: String,
    val minAppVersion: String,
    val modules: Map<String, Boolean>,
    val permissions: Set<String>,
    val credentials: List<OfflineCredential>?,
    val datasets: List<DownloadedDatasetPage>,
    val credentialsValidUntil: java.time.Instant? = null,
    val sharedSessionIdleSeconds: Long? = null,
)

interface MobileSyncGateway {
    fun pull(request: MobilePullRequest): MobilePullResponse

    fun push(operations: List<SyncOperationJson>): List<SyncOperationResult>
}

data class SyncOperationJson(
    val opId: String,
    val seq: Long,
    val opType: String,
    val entityId: String,
    val payload: JsonElement,
    val fileIds: List<String>,
    val deviceTime: String,
)

data class SyncOperationResult(
    val opId: String,
    val status: OperationResultStatus,
    val code: String?,
    val message: String?,
    val originalStatus: String? = null,
)

interface DatasetPageStore {
    fun apply(
        datasetCode: String,
        rows: List<DownloadedDatasetRow>,
        deletedIds: List<String>,
        cursor: Long?,
    )

    fun cursor(datasetCode: String): Long?

    fun localVersions(datasetCode: String): List<LocalVersion>

    fun initialIncrementalCursors(): Map<String, Long> = emptyMap()

    fun initialWindowedVersions(): Map<String, List<LocalVersion>> = emptyMap()
}

interface OfflineCredentialSnapshotStore {
    fun replace(
        credentials: List<OfflineCredential>,
        synchronizedAt: java.time.Instant,
        validUntil: java.time.Instant,
        sharedSessionIdleSeconds: Long,
    )
}

data class PullResult(
    val serverTime: String,
    val minAppVersion: String,
    val modules: Map<String, Boolean>,
    val permissions: Set<String>,
    val sharedSessionIdleSeconds: Long?,
)

class SyncPullClient(
    private val gateway: MobileSyncGateway,
    private val datasets: DatasetPageStore,
    private val credentials: OfflineCredentialSnapshotStore,
    private val appVersion: String,
    private val terminalMode: TerminalMode,
    private val maximumPagesPerDataset: Int = 100_000,
) {
    fun synchronize(): PullResult {
        val incremental = datasets.initialIncrementalCursors().toMutableMap()
        val windowed = datasets.initialWindowedVersions().toMutableMap()
        require(incremental.keys.intersect(windowed.keys).isEmpty()) { "本地同步数据集不能同时使用增量和窗口游标" }
        val collected = linkedMapOf<String, DatasetAccumulator>()
        var response = gateway.pull(MobilePullRequest(appVersion, incremental, windowed))
        var serverTime = response.serverTime
        var minAppVersion = response.minAppVersion
        var modules = response.modules
        var permissions = response.permissions
        val sharedSessionIdleSeconds = sessionIdleSeconds(response)

        if (terminalMode == TerminalMode.SHARED) {
            val downloaded = response.credentials ?: throw IllegalStateException("共用终端同步响应缺少离线凭据集合")
            val validUntil = response.credentialsValidUntil ?: throw IllegalStateException("共用终端同步响应缺少离线凭据有效截止时点")
            check(downloaded.all { it.expiresAt == validUntil }) { "离线凭据有效期与服务端快照不一致" }
            credentials.replace(
                downloaded,
                OffsetDateTime.parse(serverTime).toInstant(),
                validUntil,
                requireNotNull(sharedSessionIdleSeconds),
            )
        }

        response.datasets.forEach { page -> collected.accumulate(page) }
        val pageCount = mutableMapOf<String, Int>()
        while (collected.values.any(DatasetAccumulator::hasMore)) {
            val activeCodes = collected.filterValues(DatasetAccumulator::hasMore).keys.toSet()
            incremental.clear()
            windowed.clear()
            for (code in activeCodes) {
                val count = (pageCount[code] ?: 1) + 1
                check(count <= maximumPagesPerDataset) { "数据集分页超过保护上限" }
                pageCount[code] = count
                when (val accumulator = collected.getValue(code)) {
                    is DatasetAccumulator.Incremental -> {
                        incremental[code] = accumulator.cursor
                    }

                    is DatasetAccumulator.Windowed -> {
                        windowed[code] =
                            accumulator.effectiveLocal.entries
                                .sortedBy { it.key }
                                .map { (id, version) -> LocalVersion(id, version) }
                    }
                }
            }
            response = gateway.pull(MobilePullRequest(appVersion, incremental.toMap(), windowed.toMap(), activeCodes))
            serverTime = response.serverTime
            minAppVersion = response.minAppVersion
            modules = response.modules
            permissions = response.permissions
            check(sessionIdleSeconds(response) == sharedSessionIdleSeconds) { "同步分页期间终端空闲时长发生变化" }
            val returned = response.datasets.map(DownloadedDatasetPage::code).toSet()
            check(returned == activeCodes) { "分页响应数据集与请求不匹配" }
            response.datasets.forEach { page -> collected.accumulate(page) }
        }

        collected.forEach { (code, accumulator) ->
            datasets.apply(code, accumulator.rows, accumulator.deletes, accumulator.finalCursor)
        }
        return PullResult(serverTime, minAppVersion, modules, permissions, sharedSessionIdleSeconds)
    }

    private fun sessionIdleSeconds(response: MobilePullResponse): Long? =
        when (terminalMode) {
            TerminalMode.SHARED -> {
                response.sharedSessionIdleSeconds?.takeIf { it > 0 }
                    ?: throw IllegalStateException("共用终端同步响应缺少有效空闲退出时长")
            }

            TerminalMode.PERSONAL -> {
                check(response.sharedSessionIdleSeconds == null) { "个人终端同步响应不能包含共用终端空闲时长" }
                null
            }
        }

    private fun MutableMap<String, DatasetAccumulator>.accumulate(page: DownloadedDatasetPage) {
        require(page.rows.size + page.deletes.size <= PAGE_LIMIT) { "服务端数据集页面超过 1000 项" }
        require(
            page.rows
                .map(DownloadedDatasetRow::id)
                .distinct()
                .size == page.rows.size,
        ) { "数据集页面包含重复对象" }
        require(page.rows.none { it.id in page.deletes }) { "同一数据集页面同时包含对象和删除标记" }
        val old = get(page.code)
        val accumulator =
            old ?: if (page.cursor == null) {
                DatasetAccumulator.Windowed(
                    mutableListOf(),
                    mutableListOf(),
                    false,
                    null,
                    datasets.localVersions(page.code).associate { it.id to it.version }.toMutableMap(),
                )
            } else {
                DatasetAccumulator.Incremental(mutableListOf(), mutableListOf(), false, page.cursor)
            }
        accumulator.rows += page.rows
        accumulator.deletes += page.deletes
        if (accumulator is DatasetAccumulator.Windowed) {
            val previousSize = accumulator.effectiveLocal.size
            page.rows.forEach { accumulator.effectiveLocal[it.id] = it.version }
            page.deletes.forEach(accumulator.effectiveLocal::remove)
            if (page.hasMore) {
                check(accumulator.effectiveLocal.size != previousSize || page.rows.isNotEmpty() || page.deletes.isNotEmpty()) {
                    "窗口数据集声明存在后续页，但本页没有推进"
                }
            }
        }
        accumulator.more = page.hasMore
        accumulator.finalCursor = page.cursor
        if (accumulator is DatasetAccumulator.Incremental) {
            val previousCursor = (old as? DatasetAccumulator.Incremental)?.cursor
            if (page.hasMore) check(page.cursor != null && page.cursor > (previousCursor ?: -1L)) { "增量分页游标没有前进" }
            if (page.cursor != null) accumulator.cursor = page.cursor
        }
        this[page.code] = accumulator
    }

    private sealed class DatasetAccumulator(
        val rows: MutableList<DownloadedDatasetRow>,
        val deletes: MutableList<String>,
        var more: Boolean,
        var finalCursor: Long?,
    ) {
        fun hasMore(): Boolean = more

        class Incremental(
            rows: MutableList<DownloadedDatasetRow>,
            deletes: MutableList<String>,
            more: Boolean,
            var cursor: Long,
        ) : DatasetAccumulator(rows, deletes, more, cursor)

        class Windowed(
            rows: MutableList<DownloadedDatasetRow>,
            deletes: MutableList<String>,
            more: Boolean,
            finalCursor: Long?,
            val effectiveLocal: MutableMap<String, Long>,
        ) : DatasetAccumulator(rows, deletes, more, finalCursor)
    }

    private companion object {
        const val PAGE_LIMIT = 1000
    }
}

class SyncPushClient(
    private val gateway: MobileSyncGateway,
    private val queue: OperationQueue,
    private val filesReady: (List<String>) -> Boolean,
) {
    @Synchronized
    fun pushNextBatch(): Int = send(queue.nextBatch(), false)

    // 只允许原身份隔离仓显式核对单个原号。是否可重试由服务端在操作锁内裁定。
    @Synchronized
    fun recoverReviewed(id: UUID): Int {
        val op = queue.awaitingReview(id) ?: return 0
        return send(listOf(op), true)
    }

    private fun send(
        candidates: List<QueuedOperation>,
        reviewed: Boolean,
    ): Int {
        // Q-646 旧队列中的开工不能走补传。待核原件保持原状，避免误传其附件。
        val (starts, batch) = candidates.partition { it.opType == WORK_ORDER_START }
        if (!reviewed) {
            starts.forEach { queue.recordResult(it.opId, OperationResultStatus.REJECTED, "开工须在线办理，请先核对原单") }
        }
        if (batch.isEmpty() || !filesReady(batch.flatMap { it.fileIds }.distinct())) return 0
        if (!reviewed) batch.forEach { queue.markSending(it.opId) }
        val request =
            batch.map { operation ->
                val payload =
                    try {
                        Json.parseToJsonElement(operation.payload).jsonObject
                    } catch (exception: Exception) {
                        queue.recordResult(operation.opId, OperationResultStatus.REJECTED, "本地操作载荷不是 JSON 对象")
                        throw IllegalArgumentException("待同步操作载荷无效", exception)
                    }
                SyncOperationJson(
                    opId = operation.opId.toString(),
                    seq = operation.seq,
                    opType = operation.opType,
                    entityId = operation.entityId,
                    payload = payload,
                    fileIds = operation.fileIds,
                    deviceTime = operation.deviceTime.toString(),
                )
            }
        val results =
            try {
                gateway.push(request)
            } catch (exception: Exception) {
                if (!reviewed) batch.forEach { queue.recordResult(it.opId, OperationResultStatus.RETRY, "上传暂时失败") }
                throw exception
            }
        val byId = results.groupBy(SyncOperationResult::opId)
        check(byId.keys == batch.map { it.opId.toString() }.toSet() && byId.values.all { it.size == 1 }) {
            "同步响应与请求操作不匹配，保留待传队列"
        }
        return results.count { result ->
            queue.settle(UUID.fromString(result.opId), result.status, result.message, result.originalStatus, reviewed)
        }
    }
}

interface NotificationInboxStore {
    fun persist(
        messageId: UUID,
        recipientUserId: UUID,
        content: String,
    )
}

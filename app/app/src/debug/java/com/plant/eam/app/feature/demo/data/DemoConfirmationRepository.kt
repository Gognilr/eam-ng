package com.plant.eam.app.feature.demo.data

import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.generated.api.FileUploadControllerApi
import com.plant.eam.app.generated.model.FileUploadInitRequest
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.sync.MobilePullRequest
import com.plant.eam.app.sync.MobileSyncGateway
import com.plant.eam.app.sync.OperationResultStatus
import com.plant.eam.app.sync.SyncOperationJson
import com.plant.eam.app.sync.SyncOperationResult
import com.plant.eam.app.sync.UuidV7Generator
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import retrofit2.Response
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal enum class UploadStage { CHECK, PARTS, COMPLETE, PUSH, RETRY, REVIEW, CONFLICT, SAVED }

@Serializable
internal data class DemoConfirmation(
    val confirmationId: String,
    val confirmedAt: String,
    val sourceDigest: String,
    val stage: UploadStage,
    val received: Set<Int> = emptySet(),
    val retryCount: Int = 0,
    val retryAt: Long = 0,
)

// 规格：P5 §4.1，06 §4.2，Q-669。只由前台的确认、续传或原号核对调用。
internal class DemoConfirmationRepository(
    private val rows: DemoRows,
    private val owner: String,
    private val clock: Clock,
    private val gateway: MobileSyncGateway,
    private val files: FileUploadControllerApi,
    private val version: String,
    private val current: () -> Boolean,
) {
    val drafts = DemoDrafts(rows, owner, clock, current)
    private val code = "local/demo/confirm/$owner"

    private fun guard() = check(current()) { "请由本人重新登录" }

    // 空窗口不含本机记录。只检查当前模块、权限和可用窗口，最终写范围由服务端裁定。
    fun access(requireOptions: Boolean = false): String? {
        guard()
        val response = gateway.pull(MobilePullRequest(version, emptyMap(), emptyMap(), setOf("demo.approver")))
        guard()
        check(response.modules["demo"] == true && "demo:request:create" in response.permissions)
        val page = checkNotNull(response.datasets.singleOrNull { it.code == "demo.approver" })
        check(!requireOptions || page.rows.isNotEmpty())
        return response.credentials?.singleOrNull { it.userId.toString() == owner.substringBefore('|') }?.name
    }

    fun progress(record: DemoRecord): DemoConfirmation? {
        guard()
        check(record.owner == owner)
        val row = rows.read(code).singleOrNull { it.entityId == record.entityId } ?: return null
        val state = Json.decodeFromString<DemoConfirmation>(row.rowJson)
        check(state.sourceDigest == digest(record))
        guard()
        return state
    }

    private fun digest(record: DemoRecord) = DemoPhoto.digest(Json.encodeToString(record).toByteArray())

    private fun persist(
        record: DemoRecord,
        previous: DemoConfirmation?,
        next: DemoConfirmation,
    ): DemoConfirmation =
        rows.transaction {
            guard()
            check(progress(record) == previous)
            check(drafts.history().single { it.entityId == record.entityId } == record)
            rows.write(listOf(DatasetRowEntity(code, record.entityId, 1, null, Json.encodeToString(next), clock.instant())))
            guard()
            next
        }

    fun send(
        record: DemoRecord,
        expected: DemoConfirmation?,
    ): DemoConfirmation {
        check(inFlight.compareAndSet(false, true)) { "正在上传" }
        try {
            guard()
            check(progress(record) == expected)
            check(expected?.stage != UploadStage.SAVED && expected?.stage != UploadStage.CONFLICT)
            check(expected == null || expected.retryAt <= clock.millis())
            var state = expected ?: persist(record, null, begin(record))
            val fileId = record.fileIds.singleOrNull()?.let(UUID::fromString)
            if (state.stage == UploadStage.PARTS) {
                val bytes = drafts.photo(record)
                access(requireOptions = true)
                state = parts(record, state, checkNotNull(fileId), bytes)
            } else if (state.stage == UploadStage.CHECK) {
                access()
                state = persist(record, state, state.copy(stage = UploadStage.PUSH))
            }
            if (state.stage == UploadStage.COMPLETE) {
                guard()
                val completed = runBlocking { files.complete1(checkNotNull(fileId)) }.checked().body()
                check(completed?.id == fileId)
                state = persist(record, state, state.copy(stage = UploadStage.PUSH))
            }
            // 消耗一次明确 RETRY。此后若丢响应，只能由本人再次核对。
            if (state.stage == UploadStage.RETRY) {
                state = persist(record, state, state.copy(stage = UploadStage.PUSH, retryAt = 0))
            }
            guard()
            val result = gateway.push(listOf(operation(record, state))).singleOrNull()
            guard()
            return persist(record, state, settle(state, result))
        } finally {
            inFlight.set(false)
        }
    }

    private fun begin(record: DemoRecord): DemoConfirmation {
        val at = Instant.ofEpochMilli(clock.millis())
        val id = UuidV7Generator.generate(at).toString()
        val filled = Instant.parse(record.deviceTime)
        check(record.opType == "demo.request.create" && filled <= at && record.fileIds.size <= 1)
        checkTimedId(record.opId, filled)
        record.fileIds.singleOrNull()?.let {
            val captured = Instant.parse(checkNotNull(record.capturedAt))
            check(captured <= filled)
            checkTimedId(it, captured)
        }
        check((record.fileIds + listOf(id, record.opId, record.entityId)).distinct().size == record.fileIds.size + 3)
        val stage = if (record.fileIds.isEmpty()) UploadStage.CHECK else UploadStage.PARTS
        return DemoConfirmation(id, at.toString(), digest(record), stage)
    }

    private fun checkTimedId(
        value: String,
        at: Instant,
    ) {
        val id = UUID.fromString(value)
        check(id.version() == 7 && id.variant() == 2 && (id.mostSignificantBits ushr 16) == at.toEpochMilli())
    }

    private fun parts(
        record: DemoRecord,
        start: DemoConfirmation,
        fileId: UUID,
        bytes: ByteArray,
    ): DemoConfirmation {
        val init = FileUploadInitRequest(fileId, "PHOTO", "demo.jpg", bytes.size.toLong(), checkNotNull(record.sha256))
        guard()
        val session = checkNotNull(runBlocking { files.initialize1(init) }.checked().body())
        val size = checkNotNull(session.chunkSize)
        check(session.fileId == fileId && size == CHUNK_BYTES)
        val last = bytes.lastIndex / size
        val received = checkNotNull(session.received).toSet()
        check(received.all { it in 0..last } && received.containsAll(start.received))
        var state = persist(record, start, start.copy(received = received))
        for (number in 0..last) {
            if (number in received) continue
            val offset = number * size
            val part = bytes.copyOfRange(offset, offset + minOf(size, bytes.size - offset))
            guard()
            runBlocking { files.putChunk(fileId, number, part) }.checked()
            state = persist(record, state, state.copy(received = state.received + number))
        }
        // complete 可能已在服务端提交。此检查点之后初始化会发生冲突。
        return persist(record, state, state.copy(stage = UploadStage.COMPLETE))
    }

    private fun <T> Response<T>.checked(): Response<T> {
        if (!isSuccessful) throw MobileHttpResponseException.fromResponse(code(), "照片上传", errorBody())
        guard()
        return this
    }

    private fun operation(
        record: DemoRecord,
        state: DemoConfirmation,
    ): SyncOperationJson {
        val payload =
            buildJsonObject {
                put("draft", record.payload)
                put("owner", record.owner)
                put("localOpId", record.opId)
                put("filledAt", record.deviceTime)
                if (record.fileIds.isNotEmpty()) {
                    put("capturedAt", checkNotNull(record.capturedAt))
                    put("sha256", checkNotNull(record.sha256))
                }
            }
        return SyncOperationJson(
            state.confirmationId,
            record.seq,
            "demo.request.confirm",
            record.entityId,
            payload,
            record.fileIds,
            state.confirmedAt,
        )
    }

    private fun settle(
        state: DemoConfirmation,
        result: SyncOperationResult?,
    ): DemoConfirmation {
        if (result == null || result.opId != state.confirmationId) return state.copy(stage = UploadStage.REVIEW)
        val stage =
            when (result.status) {
                OperationResultStatus.APPLIED -> {
                    UploadStage.SAVED
                }

                OperationResultStatus.REJECTED -> {
                    UploadStage.CONFLICT
                }

                OperationResultStatus.PENDING_REVIEW -> {
                    UploadStage.REVIEW
                }

                OperationResultStatus.DUPLICATE -> {
                    when (result.originalStatus) {
                        "APPLIED" -> UploadStage.SAVED
                        "REJECTED" -> UploadStage.CONFLICT
                        else -> UploadStage.REVIEW
                    }
                }

                OperationResultStatus.RETRY -> {
                    val wait = (FIRST_RETRY_MS shl state.retryCount.coerceAtMost(6)).coerceAtMost(MAX_RETRY_MS)
                    return state.copy(stage = UploadStage.RETRY, retryCount = state.retryCount + 1, retryAt = clock.millis() + wait)
                }
            }
        return state.copy(stage = stage)
    }

    private companion object {
        val inFlight = AtomicBoolean()
        const val CHUNK_BYTES = 1024 * 1024 // 06 §4.3 文件分片协议
        const val FIRST_RETRY_MS = 30_000L // 06 §4.2 指数退避
        const val MAX_RETRY_MS = 30 * 60_000L
    }
}

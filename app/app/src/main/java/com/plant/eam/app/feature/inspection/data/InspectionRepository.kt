package com.plant.eam.app.feature.inspection.data

import com.plant.eam.app.feature.verify.data.FieldPhotoUpload
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.generated.model.BindTagRequest
import com.plant.eam.app.generated.model.CheckpointView
import com.plant.eam.app.generated.model.FieldTask
import com.plant.eam.app.network.AppApiBundle
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.app.sync.RetrofitMobileSyncGateway
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import retrofit2.Response
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal class InspectionTicket(
    val user: UUID,
    val registration: TerminalRegistration,
    val execute: Boolean,
    val manage: Boolean,
    val pulledAt: Instant,
    val epoch: String?,
    val anomalyRights: Set<String> = emptySet(),
    val repairRights: Set<String> = emptySet(),
    val fieldRights: Set<String> = emptySet(),
    val valid: () -> Boolean,
)

internal class InspectionChanged : IllegalStateException("巡检原件、当前实物或权限已变化")

internal class CheckpointPage(
    val points: List<CheckpointView>,
    val page: Int,
    val more: Boolean,
    val query: String,
    val pending: List<InspectionEntry>,
)

internal fun InspectionEntry.description(): String =
    when (attempt.step) {
        VerificationStep.PARTS -> "照片 ${attempt.photoIndex + 1}/${photos.size}，已确认 ${attempt.received.size} 片，待续传"
        VerificationStep.COMPLETE -> "待原号核对照片合并"
        VerificationStep.PUSH, VerificationStep.REVIEW -> "回执待核对，请勿重复操作"
        VerificationStep.RETRY -> "服务暂未处理，等待原号重试"
        VerificationStep.REJECTED -> "已拒绝 · ${notice.ifBlank { "请重新核对现场依据" }}"
        VerificationStep.APPLIED -> notice.ifBlank { "已收件，判定请核对原单" }
    }

private fun safeReason(code: String?) =
    when (code) {
        "INSP-005" -> "请核对窗口、补交时限和设备时钟"
        "INSP-006" -> "打卡点、标签或异常凭据不符"
        "INSP-007" -> "照片不完整或归属不符"
        "INSP-008" -> "任务或点位已变化"
        "INSP-009" -> "实物状态或启停版本已变化"
        "INSP-010", "INSP-011", "INSP-012" -> "请核对异常状态、依据、策略及处置要求"
        "SYNC-001" -> "原时间或身份无法证明，不得重签"
        "SYNC-004" -> "终端或数据范围不可核实"
        "SYNC-005" -> "操作号与原件不一致"
        else -> "核对权限、版本和原件"
    }

internal class InspectionRepository(
    private val ticket: InspectionTicket,
    private val api: AppApiBundle,
    private val store: InspectionStore,
    private val clock: Clock,
    private val current: () -> Boolean,
) {
    private val gateway = RetrofitMobileSyncGateway(api.sync)
    private val uploader = FieldPhotoUpload(api.files, current)

    private fun guard() = check(ticket.epoch == null && current())

    private fun <T> request(block: suspend () -> Response<T>): T {
        guard()
        val response = runBlocking { block() }
        guard()
        if (!response.isSuccessful) {
            throw MobileHttpResponseException.fromResponse(response.code(), "巡检", response.errorBody())
        }
        return checkNotNull(response.body())
    }

    fun identity(
        admin: Boolean,
        anomaly: String? = null,
        repair: String? = null,
        field: String? = null,
    ): Pair<String, Boolean> {
        val me = request { api.auth.me() }
        val reg = ticket.registration
        val rights = me.permissions.orEmpty().toSet()
        val allowed =
            when {
                field != null -> {
                    field in ticket.fieldRights && field in rights &&
                        (field != RUN_RECORD || InspectionAccess.canRecordRun(rights))
                }

                repair != null -> {
                    repair in ticket.repairRights && repair in rights && WORK_VIEW in rights
                }

                anomaly != null -> {
                    anomaly in ticket.anomalyRights && anomaly in rights
                }

                admin -> {
                    ticket.manage && InspectionAccess.MANAGE in rights
                }

                else -> {
                    ticket.execute && InspectionAccess.EXECUTE in rights
                }
            }
        if (!allowed || !InspectionAccess.controlled(reg.deviceKind, reg.mode) ||
            me.id != ticket.user || me.orgUnitId == null || me.personId == null || me.deviceId == null ||
            me.mustChangePassword != false || me.deviceKind != reg.deviceKind || me.deviceMode != reg.mode.name ||
            me.loginType.isNullOrBlank() || me.loginType == "OFFLINE_PIN"
        ) {
            throw InspectionChanged()
        }
        return me.username.orEmpty() to InspectionAccess.canRecordRun(rights)
    }

    fun checkpoints(
        query: String,
        page: Int,
    ): CheckpointPage {
        check(ticket.manage && page > 0)
        val response = request { api.inspection.inspectionNfcList(query.trim().takeIf { it.isNotEmpty() }, page) }
        check(response.page == page.toLong())
        val points = checkNotNull(response.items)
        val ids = points.map { checkNotNull(it.id).toString() }
        val pending = store.entries().filter { it.action == BIND && it.pending && it.entity in ids }
        return CheckpointPage(points, page, page * checkNotNull(response.propertySize) < checkNotNull(response.total), query, pending)
    }

    private fun field(id: String): FieldTask {
        check(ticket.execute)
        val latest = request { api.inspection.inspectionFieldTask(UUID.fromString(id)) }
        if (latest.taskId.toString() != id || latest.status == "CANCELLED") throw InspectionChanged()
        return latest
    }

    fun open(packet: InspectionPacket): RouteSheet {
        val latest =
            field(
                packet.task
                    .getValue("taskId")
                    .jsonPrimitive.content,
            )
        return try {
            packet.sheet(latest)
        } catch (_: RuntimeException) {
            throw InspectionChanged()
        }
    }

    private fun <T> exclusive(block: () -> T): T {
        check(sending.compareAndSet(false, true))
        return try {
            guard()
            block()
        } finally {
            sending.set(false)
        }
    }

    fun bind(
        point: CheckpointView,
        uid: String?,
        pending: InspectionEntry?,
        at: Instant,
    ): InspectionEntry =
        exclusive {
            identity(true)
            val id = checkNotNull(point.id)
            check(BIND in point.availableActions.orEmpty())
            val entry =
                pending ?: run {
                    check(uid != null && uid.matches(Regex("(?:[A-F0-9]{2}){1,16}")))
                    val version = checkNotNull(point.version)
                    val body = buildJsonObject { put("uid", uid) }
                    store.freeze(id.toString(), version, BIND, 0, body, emptyList(), emptyMap(), at)
                }
            check(entry.entity == id.toString() && entry.action == BIND)
            store.requireCurrent(entry)
            val op = entry.attempt
            val body =
                BindTagRequest(
                    entry.version,
                    UUID.fromString(op.opId),
                    entry.payload
                        .getValue("uid")
                        .jsonPrimitive.content,
                )
            val bound =
                try {
                    request { api.inspection.inspectionNfcBind(id, body) }
                } catch (http: MobileHttpResponseException) {
                    if (http.statusCode !in setOf(400, 409, 422)) throw http
                    return@exclusive store.advance(entry, op.copy(step = VerificationStep.REJECTED), "绑定未确认，请刷新点位与版本")
                }
            if (bound.checkpointId != id || bound.opId != body.opId || bound.version != entry.version + 1 || bound.boundAt == null) {
                return@exclusive store.advance(entry, op.copy(step = VerificationStep.REVIEW))
            }
            store.advance(entry, op.copy(step = VerificationStep.APPLIED), "原绑定回执已核对 · 版本 ${bound.version}")
        }

    fun act(
        packet: InspectionPacket,
        shown: RouteSheet,
        action: String,
        seq: Int,
        input: FieldCapture,
        at: Instant,
    ): InspectionEntry =
        exclusive {
            val runAllowed = identity(false).second
            if (input.states.isNotEmpty() && !runAllowed) throw InspectionChanged()
            val fresh = open(packet)
            if (shown != fresh) throw InspectionChanged()
            val payload = fieldPayload(fresh, action, seq, input, at)
            val machines =
                fresh.stops
                    .singleOrNull { it.seq == seq }
                    ?.machines
                    .orEmpty()
                    .associate { it.id to it.version }
            val entry = store.freeze(fresh.id, fresh.version, action, seq, payload, input.photos(), machines, at)
            send(entry)
        }

    fun anomalyPage(
        page: Int,
        status: String?,
    ) = request { api.inspection.inspectionFieldAnomalies(status = status, page = page) }

    fun anomalyDetail(id: UUID) = request { api.inspection.inspectionFieldAnomaly(id) }

    fun anomalyTarget(
        code: String,
        location: Boolean,
    ) = request { api.inspection.inspectionFieldAnomalyTarget(code, location) }

    fun anomalyPhoto(
        id: UUID,
        file: UUID,
    ) = request { api.inspection.inspectionFieldAnomalyPhoto(id, file) }

    fun submitAnomaly(
        input: AnomalyInput,
        at: Instant,
    ): InspectionEntry =
        exclusive {
            identity(false, checkNotNull(anomalyPermission(input.operation)))
            val entry =
                store.freeze(
                    input.entity.toString(),
                    input.version,
                    input.operation,
                    0,
                    input.payload,
                    input.photos,
                    emptyMap(),
                    at,
                    input.code,
                )
            send(entry)
        }

    fun recover(original: InspectionEntry): InspectionEntry =
        exclusive {
            check(original.action != BIND && original.attempt.retryAt <= clock.millis())
            identity(false, anomalyPermission(original.action))
            store.requireCurrent(original)
            send(original)
        }

    // 未发的分片与明确 RETRY 要求原版本和动作仍在。已发未知可在状态前进后核对同号原件。
    private fun recheck(entry: InspectionEntry) {
        val right = anomalyPermission(entry.action)
        if (right != null) {
            identity(false, right)
            if (entry.dispatched && entry.attempt.step in setOf(VerificationStep.PUSH, VerificationStep.REVIEW)) return
            if (entry.action == HANDLE) {
                val detail = anomalyDetail(UUID.fromString(entry.entity))
                val action =
                    entry.payload
                        .getValue("action")
                        .jsonPrimitive.content
                val anomaly = detail.anomaly ?: throw InspectionChanged()
                if (anomaly.version != entry.version || anomaly.id.toString() != entry.entity ||
                    action !in mobileHandling || action !in detail.availableActions.orEmpty()
                ) {
                    throw InspectionChanged()
                }
            } else {
                val target = anomalyTarget(checkNotNull(entry.referenceCode), "equipmentId" !in entry.payload)
                if (!entry.sameTarget(target)) throw InspectionChanged()
            }
            return
        }
        val task = field(entry.entity)
        if (task.planVersion !=
            entry.payload
                .getValue("planVersion")
                .jsonPrimitive.int
        ) {
            throw InspectionChanged()
        }
        val point = task.stops?.singleOrNull { it.seq == entry.stop }
        if (entry.stop > 0 && (point == null || point.taskPointId?.toString() != entry.payload["taskPointId"]?.jsonPrimitive?.content)) {
            throw InspectionChanged()
        }
        if (entry.dispatched && entry.attempt.step in setOf(VerificationStep.PUSH, VerificationStep.REVIEW)) return
        val offered = if (entry.stop == 0) task.availableActions else point?.availableActions
        if (task.version != entry.version || entry.action !in offered.orEmpty()) throw InspectionChanged()
        val machines = point?.machines.orEmpty().associate { it.equipment?.equipmentId.toString() to it.equipment?.version }
        if (entry.equipment != machines) throw InspectionChanged()
    }

    private fun send(original: InspectionEntry): InspectionEntry {
        var entry = original
        store.requireCurrent(entry)
        recheck(entry)
        while (entry.attempt.photoIndex < entry.photos.size) {
            val photo = entry.photos[entry.attempt.photoIndex]
            uploader.upload(entry.attempt, photo, store.photo(photo), entry.photos.size, "inspection.jpg") {
                entry = store.advance(entry, it)
            }
        }
        if (original.attempt.photoIndex < original.photos.size) {
            // 最后一片完成到真正推送之间仍须复核原点和实物。
            recheck(entry)
        }
        if (entry.attempt.step != VerificationStep.PUSH) {
            check(entry.attempt.step == VerificationStep.REVIEW || entry.attempt.step == VerificationStep.RETRY)
            entry = store.advance(entry, entry.attempt.copy(step = VerificationStep.PUSH, retryAt = 0))
        }
        entry = store.dispatch(entry)
        guard()
        val reply = gateway.push(listOf(entry.operation())).singleOrNull()
        guard()
        val next = settleInspection(entry.attempt, reply, clock.instant())
        val notice =
            when (next.step) {
                VerificationStep.REJECTED -> {
                    safeReason(reply?.code)
                }

                VerificationStep.APPLIED -> {
                    when {
                        anomalyPermission(entry.action) != null -> {
                            val result =
                                when (entry.action) {
                                    URGENT -> "紧急异常已登记，抢修进度请查原异常。隐患与通知未确认，请同时电话通知"
                                    REPORT -> "异常已登记，后续处置请查异常台账"
                                    else -> "已记录现场处置，请核对最新状态"
                                }
                            if (reply?.message?.contains("时间存疑") == true) "$result · 终端时间存疑" else result
                        }

                        reply?.message?.contains("时间存疑") == true -> {
                            "终端时间存疑，收件待核对，不计作正常完成"
                        }

                        reply?.message?.contains("连续同值") == true -> {
                            "已收件，连续同值请核对"
                        }

                        else -> {
                            "已收件，原判及迟传请核对执行组记录"
                        }
                    }
                }

                else -> {
                    ""
                }
            }
        return store.advance(entry, next, notice)
    }

    private companion object {
        val sending = AtomicBoolean()
    }
}

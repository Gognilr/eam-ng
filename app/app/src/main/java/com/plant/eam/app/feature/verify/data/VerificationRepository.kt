package com.plant.eam.app.feature.verify.data

import com.plant.eam.app.feature.scan.data.assetRoute
import com.plant.eam.app.generated.api.FileUploadControllerApi
import com.plant.eam.app.generated.api.VerificationControllerApi
import com.plant.eam.app.generated.model.VerificationMobileView
import com.plant.eam.app.generated.model.VerificationMobileView.Result
import com.plant.eam.app.generated.model.VerificationMobileView.Status
import com.plant.eam.app.generated.model.VerificationPhoto
import com.plant.eam.app.generated.model.VerificationProposal
import com.plant.eam.app.generated.model.VerificationTargetView
import com.plant.eam.app.sync.MobileSyncGateway
import com.plant.eam.app.sync.OperationResultStatus
import com.plant.eam.app.sync.SyncOperationJson
import com.plant.eam.app.sync.SyncOperationResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private const val TIME_ORDERED_UUID_VERSION = 7

internal class VerificationDetail(
    val record: VerificationRecord,
    val remote: VerificationMobileView?,
    val photos: List<ByteArray>,
    val action: String?,
)

// Q-692。同步网关只用于本人按下按钮的一次原操作。回读、登录和常规同步都不触发发送。
internal class VerificationRepository(
    private val store: VerificationStore,
    private val api: VerificationControllerApi,
    files: FileUploadControllerApi,
    private val gateway: MobileSyncGateway,
    private val clock: Clock,
    private val current: () -> Boolean,
) {
    private val uploader = PlateUpload(store, files, current)

    private fun guard() = check(current()) { "核对会话已结束" }

    private fun target(raw: String): VerificationTargetView {
        requireNotNull(assetRoute(raw))
        guard()
        val view = runBlocking { api.assetVerifyTargetGet(raw) }.verifiedBody()
        guard()
        return view.checked(raw)
    }

    fun models(
        form: VerificationForm,
        query: String,
    ): com.plant.eam.app.generated.model.VerificationChoices {
        guard()
        val original = form.basis.checked(form.raw)
        check(original.target.equipmentId != null)
        val choices = runBlocking { api.assetVerifyModelsList(form.raw, query) }.verifiedBody()
        guard()
        check(choices.target == original.target)
        check(choices.items.distinctBy { it.id }.size == choices.items.size)
        return choices
    }

    fun open(
        raw: String,
        snapshot: String?,
    ): VerificationForm {
        val view = target(raw)
        check(view.availableActions.offers("confirm") || view.availableActions.offers("submit"))
        return store.begin(raw, view, snapshot)
    }

    // 点击时确认仍然在线。未向服务器传任何文件或操作就断网，只能冻结为未办理的本机草稿。
    fun prepareDirect(
        form: VerificationForm,
        result: Result,
        proposal: VerificationProposal?,
        photos: List<PlateShot>,
        click: Instant,
    ): VerificationRecord {
        val direct =
            try {
                recheck(form, "submit")
                true
            } catch (_: IOException) {
                guard()
                false
            }
        return store.save(form, result, proposal, photos, direct, click)
    }

    private fun recheck(record: VerificationRecord) = recheck(record.form, if (record.confirming) "confirm" else "submit")

    private fun recheck(
        form: VerificationForm,
        action: String,
    ) {
        val original = form.basis
        val fresh = target(form.raw)
        val unchanged =
            fresh.target == original.target && fresh.original == original.original &&
                fresh.equipCode == original.equipCode && fresh.locationCode == original.locationCode && fresh.tagNo == original.tagNo &&
                fresh.installedAt?.toInstant() == original.installedAt?.toInstant()
        if (!unchanged || !fresh.availableActions.offers(action)) {
            store.invalidate()
            error("核对依据或可用动作已变化")
        }
    }

    private fun readBack(record: VerificationRecord): VerificationMobileView {
        val op = checkNotNull(record.attempt)
        val id = UUID.fromString(record.form.entityId)
        guard()
        val view = runBlocking { api.assetVerifyRecordMine(id) }.verifiedBody()
        guard()
        val basis = record.form.basis
        check(view.entityId == id && view.target == basis.target && view.original == basis.original)
        check(view.id.version() == TIME_ORDERED_UUID_VERSION && view.id != id && view.version >= 0)
        check(view.result == record.result && view.proposed == record.proposal)
        check(OffsetDateTime.parse(view.filledAt).toInstant() == Instant.parse(record.filledAt))
        check(view.photos == record.photos.map { VerificationPhoto(UUID.fromString(it.fileId), it.capturedAt) })
        val confirmation = if (record.confirming) op.opId else op.confirmationId
        check(view.confirmationId?.toString() == confirmation)
        check((view.status == Status.DRAFT) == (view.submittedAt == null))
        if (op.draftId != null) {
            check(view.id.toString() == op.draftId)
            val version = checkNotNull(op.version)
            if (view.submittedAt == null) check(view.version == version) else check(view.version > version)
        }
        if (op.step == VerificationStep.APPLIED) check(record.confirming == (view.submittedAt == null))
        return view
    }

    fun inspect(record: VerificationRecord): VerificationDetail {
        store.requireCurrent(record)
        val op = record.attempt
        val view =
            if (op?.step == VerificationStep.APPLIED || op?.draftId != null) {
                readBack(record)
            } else {
                recheck(record)
                null
            }
        val action =
            when (op?.step) {
                null -> "确认上传草稿"
                VerificationStep.REJECTED -> null
                VerificationStep.APPLIED -> if (view?.availableActions?.offers("submit") == true && record.confirming) "提交核对" else null
                VerificationStep.PUSH, VerificationStep.REVIEW -> "核对原回执"
                VerificationStep.RETRY -> "原号重试"
                VerificationStep.PARTS, VerificationStep.COMPLETE -> "继续原上传"
            }
        val photos = record.photos.map(store::photo)
        store.requireCurrent(record)
        val canResume =
            when {
                view == null -> true
                view.submittedAt == null -> view.availableActions.offers("submit")
                else -> op?.step == VerificationStep.PUSH || op?.step == VerificationStep.REVIEW
            }
        return VerificationDetail(record, view, photos, action.takeIf { canResume })
    }

    fun send(
        expected: VerificationRecord,
        draft: VerificationMobileView? = null,
        click: Instant = Instant.ofEpochMilli(clock.millis()),
    ): VerificationRecord {
        check(sending.compareAndSet(false, true)) { "正在核对原操作" }
        try {
            guard()
            store.requireCurrent(expected)
            val previous = expected.attempt
            check(previous?.step != VerificationStep.REJECTED)
            check(previous == null || previous.retryAt <= click.toEpochMilli())
            check((draft != null) == (previous?.step == VerificationStep.APPLIED))
            expected.photos.forEach { store.photo(it) }
            if (draft != null) {
                check(expected.confirming && readBack(expected) == draft && draft.availableActions.offers("submit"))
            } else if (previous?.draftId != null) {
                val fresh = readBack(expected)
                // 已见正式单时仅允许核实在途的同号回执，不再创建提交操作。
                if (fresh.submittedAt == null) {
                    check(fresh.availableActions.offers("submit"))
                } else {
                    check(previous.step == VerificationStep.PUSH || previous.step == VerificationStep.REVIEW)
                }
            } else {
                recheck(expected)
            }
            var record =
                if (previous == null || draft != null) {
                    store.startOnline(expected, click, draft)
                } else {
                    expected
                }
            while (checkNotNull(record.attempt).photoIndex < record.photos.size) {
                record = uploader.upload(record)
            }
            val op = checkNotNull(record.attempt)
            if (record.photos.isNotEmpty() && op.draftId == null) recheck(record)
            if (op.step != VerificationStep.PUSH) {
                check(op.step == VerificationStep.REVIEW || op.step == VerificationStep.RETRY)
                record = store.checkpoint(record, op.copy(step = VerificationStep.PUSH, retryAt = 0))
            }
            store.requireCurrent(record)
            val request = record.operation()
            guard()
            val result = gateway.push(listOf(request)).singleOrNull()
            guard()
            return store.checkpoint(record, settle(checkNotNull(record.attempt), result))
        } finally {
            sending.set(false)
        }
    }

    private fun settle(
        op: VerificationAttempt,
        result: SyncOperationResult?,
    ): VerificationAttempt {
        if (result == null || result.opId != op.opId ||
            (result.status != OperationResultStatus.DUPLICATE && result.originalStatus != null)
        ) {
            return op.copy(step = VerificationStep.REVIEW)
        }
        val step =
            when (result.status) {
                OperationResultStatus.APPLIED -> {
                    VerificationStep.APPLIED
                }

                OperationResultStatus.REJECTED -> {
                    VerificationStep.REJECTED
                }

                OperationResultStatus.PENDING_REVIEW -> {
                    VerificationStep.REVIEW
                }

                OperationResultStatus.DUPLICATE -> {
                    when (result.originalStatus) {
                        "APPLIED" -> VerificationStep.APPLIED
                        "REJECTED" -> VerificationStep.REJECTED
                        else -> VerificationStep.REVIEW
                    }
                }

                OperationResultStatus.RETRY -> {
                    // 06 §4.2。只给出最早可重试时间，不调度后台任务。
                    val delay = (30_000L shl op.retries.coerceAtMost(6)).coerceAtMost(1_800_000L)
                    return op.copy(step = VerificationStep.RETRY, retries = op.retries + 1, retryAt = clock.millis() + delay)
                }
            }
        return op.copy(step = step)
    }

    private companion object {
        val sending = AtomicBoolean()
    }
}

// B01 §3.7。只显式写入协议白名单，绝不序列化客户端整张表单。
private fun VerificationRecord.operation(): SyncOperationJson {
    validate()
    val op = checkNotNull(attempt)
    val payload =
        buildJsonObject {
            put("owner", owner)
            if (op.draftId != null) {
                put("draftId", op.draftId)
                put("confirmationId", checkNotNull(op.confirmationId))
                put("version", checkNotNull(op.version))
            } else {
                if (localOpId != null) {
                    put("localOpId", localOpId)
                    put("filledAt", filledAt)
                }
                val target = form.basis.target
                putJsonObject("target") {
                    target.equipmentId?.let { put("equipmentId", it.toString()) }
                    target.equipmentVersion?.let { put("equipmentVersion", it) }
                    target.locationId?.let { put("locationId", it.toString()) }
                    target.locationVersion?.let { put("locationVersion", it) }
                    target.installationId?.let { put("installationId", it.toString()) }
                }
                put("result", result.value)
                if (proposal != null) {
                    putJsonObject("proposed") {
                        proposal.modelId?.let { put("modelId", it.toString()) }
                        proposal.name?.let { put("name", it) }
                        proposal.serialNo?.let { put("serialNo", it) }
                        proposal.useStatus?.let { put("useStatus", it) }
                        proposal.techStatus?.let { put("techStatus", it) }
                    }
                }
                putJsonArray("photos") {
                    photos.forEach { photo ->
                        add(
                            buildJsonObject {
                                put("fileId", photo.fileId)
                                put("capturedAt", photo.capturedAt)
                                put("sha256", photo.sha256)
                            },
                        )
                    }
                }
            }
        }
    return SyncOperationJson(
        op.opId,
        op.seq,
        if (confirming) "asset.verify.confirm" else "asset.verify.submit",
        form.entityId,
        payload,
        if (op.draftId == null) photos.map { it.fileId } else emptyList(),
        op.at,
    )
}

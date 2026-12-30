package com.plant.eam.app.feature.verify.data

import com.plant.eam.app.device.QrRoute
import com.plant.eam.app.feature.scan.data.assetRoute
import com.plant.eam.app.generated.model.ActionInfo
import com.plant.eam.app.generated.model.VerificationMobileView.Result
import com.plant.eam.app.generated.model.VerificationProposal
import com.plant.eam.app.generated.model.VerificationTargetView
import com.plant.eam.app.security.OfflineCredentialSnapshot
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.sync.UuidV7Generator
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

private const val VERIFICATION_TEXT_LIMIT = 100
private const val TIME_ORDERED_UUID_VERSION = 7
private const val IETF_UUID_VARIANT = 2
private const val UUID_TIME_SHIFT = 16

internal fun OfflineCredentialSnapshot.verificationSnapshot(
    user: UUID,
    now: Instant,
): String? {
    val member = credentials.singleOrNull { it.userId == user } ?: return null
    if (now < synchronizedAt || now >= validUntil || now >= member.expiresAt) return null
    return "$synchronizedAt|$validUntil"
}

internal object VerificationAccess {
    fun allowed(
        kind: String,
        mode: TerminalMode,
        enabled: Boolean,
        permissions: Set<String>,
    ): Boolean =
        (kind == "EX_PHONE" || (kind == "EX_PAD" && mode == TerminalMode.SHARED)) &&
            enabled && "asset:verify:submit" in permissions &&
            ("asset:equipment:view" in permissions || "asset:location:view" in permissions)
}

// B01 §3.2 和 VerificationCommandService.validate 的封闭取值，只用于描述差异，不触发状态动作。
internal val useLabels =
    mapOf(
        "RUNNING" to "运行",
        "STANDBY" to "备用",
        "UNDER_REPAIR" to "检修中",
        "OUTSOURCED" to "外修中",
        "IDLE" to "停用",
        "SEALED" to "封存",
        "PENDING_SCRAP" to "待报废",
        "SCRAPPED" to "已报废",
    )
internal val technicalLabels = mapOf("GOOD" to "完好", "DEFECTIVE" to "带缺陷运行", "BAD" to "不完好")

internal fun List<ActionInfo>.offers(code: String) = singleOrNull { it.code == code }?.let { it.requiresComment != true } == true

internal fun VerificationTargetView.checked(raw: String): VerificationTargetView {
    val equipment = target.equipmentId != null
    val location = target.locationId != null
    when (val route = assetRoute(raw)) {
        is QrRoute.Equipment -> check(equipment && equipCode == route.code && original != null)
        is QrRoute.Location -> check(!equipment && location && locationCode == route.code && equipCode == null && original == null)
        else -> error("请扫描设备或位置标签")
    }
    check(equipment == (target.equipmentVersion != null) && (target.equipmentVersion ?: 0) >= 0)
    check(location == (target.locationVersion != null) && (target.locationVersion ?: 0) >= 0)
    check(location == !locationCode.isNullOrBlank())
    check((location && equipment) == (target.installationId != null))
    check((target.installationId != null) == (installedAt != null))
    return this
}

@Serializable
internal data class VerificationForm(
    val entityId: String,
    val raw: String,
    val basis: VerificationTargetView,
) {
    fun validate(
        result: Result,
        proposal: VerificationProposal?,
    ) {
        basis.checked(raw)
        check((result == Result.EXTRA) == (basis.target.equipmentId == null))
        if (result == Result.MATCH || result == Result.NOT_FOUND) require(proposal == null)
        if (result == Result.MISMATCH) requireNotNull(proposal)
        if (proposal == null) return
        val old = basis.original
        require(proposal != VerificationProposal())
        if (proposal.modelId != null) {
            require(result == Result.MISMATCH && basis.target.equipmentId != null && proposal.modelId != old?.modelId)
        }
        for (text in listOfNotNull(proposal.name, proposal.serialNo)) {
            require(text.isNotBlank() && text == text.trim() && text.length <= VERIFICATION_TEXT_LIMIT && '\u0000' !in text)
        }
        require(proposal.name == null || proposal.name != old?.name)
        require(proposal.serialNo == null || proposal.serialNo != old?.serialNo)
        proposal.useStatus?.let { require(it in useLabels && it != old?.useStatus) }
        proposal.techStatus?.let { require(it in technicalLabels && it != old?.techStatus) }
    }
}

@Serializable
internal data class PlateMeta(
    val fileId: String,
    val capturedAt: String,
    val sha256: String,
    val bytes: Int,
) {
    fun verified(content: ByteArray): ByteArray {
        check(content.size == bytes && bytes > 0 && digest(content) == sha256) { "照片不完整" }
        return content
    }
}

internal class PlateShot private constructor(
    val meta: PlateMeta,
    val bytes: ByteArray,
) {
    companion object {
        fun capture(
            at: Instant,
            jpeg: ByteArray,
        ): PlateShot {
            require(jpeg.isNotEmpty())
            return PlateShot(PlateMeta(newId(at), at.toString(), digest(jpeg), jpeg.size), jpeg)
        }
    }
}

internal fun digest(content: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(content).joinToString("") {
        "%02x".format(it)
    }

internal fun newId(at: Instant): String = UuidV7Generator.generate(at).toString()

// 仅表示本次联网尝试的进度，不能用于判断业务状态或代替原单回读。
internal enum class VerificationStep { PARTS, COMPLETE, PUSH, RETRY, REVIEW, REJECTED, APPLIED }

@Serializable
internal data class VerificationAttempt(
    val opId: String,
    val at: String,
    val seq: Long,
    val step: VerificationStep,
    val draftId: String? = null,
    val version: Int? = null,
    val confirmationId: String? = null,
    val photoIndex: Int = 0,
    val received: Set<Int> = emptySet(),
    val retries: Int = 0,
    val retryAt: Long = 0,
)

@Serializable
internal data class VerificationRecord(
    val owner: String,
    val form: VerificationForm,
    val result: Result,
    val proposal: VerificationProposal?,
    val photos: List<PlateMeta>,
    val filledAt: String,
    val localOpId: String?,
    val attempt: VerificationAttempt?,
    val confirmation: VerificationAttempt? = null,
) {
    val confirming get() = localOpId != null && attempt?.draftId == null

    fun validate() {
        form.validate(result, proposal)
        val ids = mutableSetOf<String>()

        fun unique(
            value: String,
            at: Instant? = null,
        ) {
            val id = UUID.fromString(value)
            check(
                id.version() == TIME_ORDERED_UUID_VERSION && id.variant() == IETF_UUID_VARIANT && id.toString() == value && ids.add(value),
            )
            if (at != null) check(id.mostSignificantBits ushr UUID_TIME_SHIFT == at.toEpochMilli())
        }
        unique(form.entityId)
        val filled = Instant.parse(filledAt)
        localOpId?.let { unique(it, filled) }
        photos.forEach {
            val captured = Instant.parse(it.capturedAt)
            check(captured <= filled)
            unique(it.fileId, captured)
        }
        if (attempt == null) {
            check(localOpId != null && confirmation == null)
            return
        }
        val click = OffsetDateTime.parse(attempt.at).toInstant()
        unique(attempt.opId, click)
        check(click == Instant.ofEpochMilli(click.toEpochMilli()) && click >= filled && attempt.seq > 0)
        if (localOpId == null) check(click == filled)
        check(attempt.photoIndex in 0..photos.size)
        if (attempt.draftId != null) {
            unique(attempt.draftId)
            val saved = checkNotNull(confirmation)
            check(saved.step == VerificationStep.APPLIED && saved.draftId == null && saved.opId == attempt.confirmationId)
            check(saved.seq < attempt.seq && saved.photoIndex == photos.size)
            val uploaded = Instant.parse(saved.at)
            check(uploaded >= filled && uploaded <= click)
            unique(saved.opId, uploaded)
            check(localOpId != null && checkNotNull(attempt.version) >= 0 && attempt.photoIndex == photos.size)
        } else {
            check(confirmation == null && attempt.version == null && attempt.confirmationId == null)
        }
    }
}

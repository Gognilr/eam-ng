package com.plant.eam.app.feature.inspection.data

import com.plant.eam.app.feature.verify.data.PlateMeta
import com.plant.eam.app.generated.model.AnomalyDetail
import com.plant.eam.app.generated.model.AnomalyItem
import com.plant.eam.app.generated.model.AnomalyTarget
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.OffsetDateTime
import java.util.UUID

internal const val ANOMALY_VIEW = "inspection:anomaly:view"
internal const val ANOMALY_REPORT = "inspection:anomaly:report"
internal const val ANOMALY_HANDLE = "inspection:anomaly:handle"
internal val ANOMALY_RIGHTS = setOf(ANOMALY_VIEW, ANOMALY_REPORT, ANOMALY_HANDLE)
internal const val REPORT = "insp.anomaly.report"
internal const val URGENT = "insp.anomaly.urgent"
internal const val HANDLE = "insp.anomaly.handle"
internal val mobileHandling = setOf("onsite-fixed", "observe", "recheck-ok")

internal fun anomalyPermission(action: String) =
    when (action) {
        REPORT, URGENT -> ANOMALY_REPORT
        HANDLE -> ANOMALY_HANDLE
        else -> null
    }

internal class AnomalyInput(
    val entity: UUID,
    val version: Int,
    val operation: String,
    val payload: JsonObject,
    val photos: List<PlateMeta>,
    val code: String?,
)

internal class OpenFinding(
    val id: UUID,
    val label: String,
)

internal fun InspectionPacket.openFindings(sheet: RouteSheet): List<OpenFinding> =
    anomalies?.get("anomalies")?.jsonArray.orEmpty().map { row ->
        val item = row.jsonObject

        fun field(name: String) = item[name]?.jsonPrimitive?.contentOrNull
        val machine = sheet.stops.flatMap { it.machines }.firstOrNull { it.id == field("equipmentId") }
        val check = machine?.rows?.firstOrNull { it.item.id == field("checkItemId") && it.point.code == field("pointCode") }
        val reminder =
            when {
                field("recheckDue") == "true" -> "观察到期，请复查"
                field("recheck") == "true" -> "本次复查"
                else -> "未关闭异常"
            }
        val until =
            field("observeUntil")?.let {
                val time = OffsetDateTime.parse(it).withOffsetSameInstant(java.time.ZoneOffset.ofHours(8))
                "复查至 " + time.toLocalDateTime().toString().replace('T', ' ')
            }
        val name = listOfNotNull(machine?.title, check?.item?.name, field("pointCode"), until).joinToString(" · ")
        OpenFinding(UUID.fromString(checkNotNull(field("id"))), "$reminder · $name · ${field("occurrenceCount")} 次")
    }

private fun JsonObjectBuilder.evidence(photos: List<PlateMeta>) {
    putJsonArray("photos") {
        photos.forEach {
            addJsonObject {
                put("fileId", it.fileId)
                put("sha256", it.sha256)
            }
        }
    }
}

internal fun fieldReport(
    target: AnomalyTarget,
    level: String,
    item: AnomalyItem?,
    point: String?,
    phenomenon: String?,
    description: String,
    photos: List<PlateMeta>,
): AnomalyInput {
    check(level in setOf("WARN", "ALARM", "URGENT") && description.isNotBlank())
    check(target.equipmentId != null || (level == "URGENT" && item == null))
    check(phenomenon == null || target.phenomena.orEmpty().any { it.code == phenomenon })
    check(item == null || item in target.items.orEmpty())
    check(if (point == null) item?.points.isNullOrEmpty() else item?.points.orEmpty().any { it.code == point })
    val body =
        buildJsonObject {
            target.equipmentId?.let { put("equipmentId", it.toString()) }
            target.locationId?.let { put("locationId", it.toString()) }
            if (item != null) {
                put("checkItemId", checkNotNull(item.id).toString())
                put("itemVersion", checkNotNull(item.version))
                point?.let { put("pointCode", it) }
            }
            put("level", level)
            phenomenon?.let { put("phenomenonCode", it) }
            put("description", description.trim())
            evidence(photos)
        }
    return AnomalyInput(
        checkNotNull(target.equipmentId ?: target.locationId),
        item?.version ?: 0,
        if (level == "URGENT") URGENT else REPORT,
        body,
        photos,
        checkNotNull(target.code),
    )
}

internal fun fieldHandling(
    detail: AnomalyDetail,
    action: String,
    comment: String,
    until: OffsetDateTime?,
    photos: List<PlateMeta>,
): AnomalyInput {
    val row = checkNotNull(detail.anomaly)
    check(action in mobileHandling && action in detail.availableActions.orEmpty())
    check(action != "onsite-fixed" || (comment.isNotBlank() && photos.isNotEmpty()))
    check((action == "observe") == (until != null))
    val version = checkNotNull(row.version)
    val body =
        buildJsonObject {
            put("version", version)
            put("action", action)
            if (comment.isNotBlank()) put("comment", comment.trim())
            until?.let { put("observeUntil", it.toString()) }
            evidence(photos)
        }
    return AnomalyInput(checkNotNull(row.id), version, HANDLE, body, photos, null)
}

internal fun InspectionEntry.sameTarget(target: AnomalyTarget): Boolean {
    fun value(key: String) = payload[key]?.jsonPrimitive?.content
    if (entity != (target.equipmentId ?: target.locationId)?.toString() ||
        value("equipmentId") != target.equipmentId?.toString() || value("locationId") != target.locationId?.toString()
    ) {
        return false
    }
    val phenomenon = value("phenomenonCode")
    if (phenomenon != null && target.phenomena.orEmpty().none { it.code == phenomenon }) return false
    val id = value("checkItemId") ?: return true
    val item = target.items.orEmpty().singleOrNull { it.id?.toString() == id } ?: return false
    if (item.version != payload["itemVersion"]?.jsonPrimitive?.int) return false
    val point = value("pointCode") ?: return item.points.isNullOrEmpty()
    return item.points.orEmpty().any { it.code == point }
}

package com.plant.eam.app.feature.inspection.data

import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.CheckItem
import com.plant.eam.app.generated.model.CheckOptions
import com.plant.eam.app.generated.model.EquipmentChoice
import com.plant.eam.app.generated.model.FieldTask
import com.plant.eam.app.generated.model.LastReading
import com.plant.eam.app.security.TerminalMode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

internal object InspectionAccess {
    const val EXECUTE = "inspection:task:execute"
    const val MANAGE = "inspection:nfc:bind"

    fun controlled(
        kind: String,
        mode: TerminalMode,
    ) = kind == "EX_PHONE" || (kind == "EX_PAD" && mode == TerminalMode.SHARED)

    fun canRecordRun(rights: Set<String>) = "asset:run-event:record" in rights && "asset:equipment:view" in rights
}

internal data class RouteStop(
    val seq: Int,
    val point: String?,
    val name: String,
    val submitted: Boolean,
    val actions: List<String>,
    val tag: String?,
    val machines: List<FieldEquipment>,
    val checkpoint: String? = null,
) {
    override fun toString() = "巡检点 $seq"

    fun canCollect(
        required: Boolean,
        input: FieldCapture,
    ): Boolean {
        if (submitted) return false
        if (SUBMIT in actions) return true
        if (!required) return actions.isEmpty()
        if (tag == null || input.scannedAt == null) return false
        return tag == input.tag || (input.reason.isNotBlank() && input.evidence.isNotEmpty())
    }
}

internal data class RouteSheet(
    val id: String,
    val planVersion: Int,
    val version: Int,
    val title: String,
    val start: Instant,
    val end: Instant,
    val status: String,
    val nfc: Boolean,
    val stops: List<RouteStop>,
    val actions: List<String>,
    val source: String = "",
) {
    override fun toString() = "本班任务"

    fun matchingTag(
        uid: String,
        local: Boolean,
    ) = stops.singleOrNull { !it.submitted && it.tag == uid && (local || CHECK_IN in it.actions) }
}

private val codec = Serializer.kotlinxSerializationJson

private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.contentOrNull

private fun JsonObject.required(name: String) = checkNotNull(text(name)).also { check(it.isNotBlank()) }

private fun JsonObject.number(name: String) = getValue(name).jsonPrimitive.int.also { check(it >= 0) }

private fun JsonObject.strings(name: String) = getValue(name).jsonArray.map { it.jsonPrimitive.content }

private fun JsonObject.rows(name: String) = getValue(name).jsonArray.map { it.jsonObject }

private fun CheckItem.frozen(options: CheckOptions): FieldItem {
    val d = checkNotNull(item)
    val known = options.phenomena.orEmpty()
    val findings =
        if (d.itemType.value != "OBSERVE") {
            emptyList()
        } else if (d.phenomena.isEmpty()) {
            known.mapNotNull { option ->
                val level = option.defaultLevel?.value ?: return@mapNotNull null
                Finding(checkNotNull(option.code), checkNotNull(option.name), level)
            }
        } else {
            d.phenomena.map { p ->
                val option = known.singleOrNull { it.code == p.code }
                Finding(p.code, option?.name ?: p.code, checkNotNull(p.level?.value ?: option?.defaultLevel?.value))
            }
        }
    val method =
        options.methods
            .orEmpty()
            .singleOrNull { it.code == d.methodCode }
            ?.name ?: d.methodCode
    return FieldItem(
        checkNotNull(id).toString(),
        checkNotNull(version),
        d.name,
        d.itemType.value,
        if (d.enabled) d.applicableStates.map { it.value } else emptyList(),
        d.points.map { FieldPoint(it.code, it.name) }.ifEmpty { listOf(FieldPoint(null, "")) },
        d.photoRule.value,
        d.warnLow?.toPlainString(),
        d.warnHigh?.toPlainString(),
        d.alarmLow?.toPlainString(),
        d.alarmHigh?.toPlainString(),
        d.countLevel?.value,
        findings,
        options.units
            .orEmpty()
            .singleOrNull { it.code == d.unitCode }
            ?.name ?: d.unitCode.orEmpty(),
        listOfNotNull(method, d.tool, d.refTag?.let { "参考位号 $it" }).joinToString(" · "),
    )
}

private fun equipment(
    source: EquipmentChoice,
    items: List<CheckItem>,
    options: CheckOptions,
    values: List<LastReading>,
    applicable: Set<String>,
): FieldEquipment {
    val id = checkNotNull(source.equipmentId).toString()
    val state = checkNotNull(source.useStatus)
    val frozen = items.sortedBy { it.item?.sort }.map { it.frozen(options) }
    check(frozen.filter { it.applies(state) }.map { it.id }.toSet() == applicable)
    val rows =
        frozen.flatMap { item ->
            item.points.map { p ->
                val last = values.singleOrNull { it.checkItemId.toString() == item.id && it.pointCode == p.code }
                val value = last?.valueNum?.toPlainString() ?: last?.valueInt?.toString()
                val previous =
                    value?.let {
                        "$it ${item.unit} · ${checkNotNull(
                            last?.recordAt,
                        ).withOffsetSameInstant(java.time.ZoneOffset.ofHours(8)).toLocalDateTime()}"
                    }
                FieldRow(id, item, p, previous)
            }
        }
    val title = listOfNotNull(source.equipCode, source.name, source.tagNo?.let { "位号 $it" }).joinToString(" · ")
    return FieldEquipment(id, checkNotNull(source.version), title, state, rows)
}

// 下载四集按任务号和冻结版本合并。实时响应只覆盖它确实授权的点、当前设备和上次值。
internal fun InspectionPacket.sheet(live: FieldTask? = null): RouteSheet {
    val id = task.required("taskId")
    val plan = task.number("planVersion")
    val start = OffsetDateTime.parse(task.required("windowStart")).toInstant()
    val end = OffsetDateTime.parse(task.required("windowEnd")).toInstant()
    val nfc = task.getValue("nfcRequired").jsonPrimitive.boolean
    val stops = route?.rows("stops").orEmpty()
    if (live != null) {
        check(live.taskId == UUID.fromString(id) && live.planVersion == plan && checkNotNull(live.version) >= task.number("taskVersion"))
        check(live.windowStart?.toInstant() == start && live.windowEnd?.toInstant() == end && live.nfcRequired == nfc)
        check(checkNotNull(live.stops).size == stops.size)
    }
    val materials = checks?.rows("machines").orEmpty().associateBy { it.required("equipmentId") }
    val previous = lastValues?.rows("readings").orEmpty().groupBy { it.required("equipmentId") }
    val options = checks?.let { codec.decodeFromJsonElement<CheckOptions>(it.getValue("options")) }
    val projected =
        stops
            .map { stop ->
                val seq = stop.number("seq")
                val point = stop.text("taskPointId")
                val checkpoint = stop.text("checkpointId")
                val now = live?.stops?.single { it.seq == seq }
                if (now != null) check(now.taskPointId?.toString() == point && now.checkpointId?.toString() == checkpoint)
                val actions = if (now != null) checkNotNull(now.availableActions) else stop.strings("availableActions")
                val ids = stop.strings("equipmentIds")
                val visible = now?.machines.orEmpty()
                if (now != null && SUBMIT in actions) check(visible.map { it.equipment?.equipmentId.toString() } == ids)
                val machines =
                    if (now != null && SUBMIT !in actions) {
                        emptyList()
                    } else {
                        ids.map { machine ->
                            val snapshot = materials.getValue(machine)
                            val real = visible.singleOrNull { it.equipment?.equipmentId.toString() == machine }
                            val meta = real?.equipment ?: codec.decodeFromJsonElement<EquipmentChoice>(snapshot)
                            val items = codec.decodeFromJsonElement<List<CheckItem>>(snapshot.getValue("items"))
                            val allowed =
                                if (real == null) {
                                    snapshot.strings("applicableItemIds").toSet()
                                } else {
                                    checkNotNull(real.items)
                                        .map { row ->
                                            check(items.single { it.id == row.id }.let { it.version == row.version && it.item == row.item })
                                            checkNotNull(row.id).toString()
                                        }.toSet()
                                }
                            val values =
                                if (real != null) {
                                    checkNotNull(real.lastValues)
                                } else {
                                    previous[machine].orEmpty().map {
                                        codec.decodeFromJsonElement<LastReading>(it)
                                    }
                                }
                            equipment(meta, items, checkNotNull(options), values, allowed)
                        }
                    }
                val label = listOfNotNull(stop.text("code"), stop.text("name")).distinct().joinToString(" · ")
                RouteStop(
                    seq,
                    point,
                    label.ifBlank { "对象组 $seq" },
                    now?.let { checkNotNull(it.submitted) } ?: stop.getValue("submitted").jsonPrimitive.boolean,
                    actions,
                    stop.text("nfcUid")?.takeIf { now == null || CHECK_IN in actions },
                    machines,
                    checkpoint,
                )
            }.sortedBy { it.seq }
    check(projected.map { it.seq }.distinct().size == projected.size)
    val kind = if (task.required("targetKind") == "ROUTE") "路线" else "对象组"
    val origin = listOfNotNull(route?.text("code"), route?.text("name")).joinToString(" ")
    return RouteSheet(
        id,
        plan,
        live?.version ?: task.number("taskVersion"),
        task.required("name"),
        start,
        end,
        live?.status ?: task.required("status"),
        nfc,
        projected,
        if (live == null) task.strings("availableActions") else checkNotNull(live.availableActions),
        listOfNotNull("计划 v$plan · $kind $origin v${task.number("targetVersion")}", task.text("shiftCode")?.let { "班次 $it" })
            .joinToString(" · "),
    )
}

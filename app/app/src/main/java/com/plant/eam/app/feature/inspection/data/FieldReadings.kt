package com.plant.eam.app.feature.inspection.data

import com.plant.eam.app.feature.verify.data.PlateMeta
import com.plant.eam.app.feature.verify.data.newId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.Instant

private const val FIELD_TEXT_LIMIT = 500

internal const val START = "insp.task.start"
internal const val CHECK_IN = "insp.point.checkin"
internal const val DAMAGE = "insp.nfc.abnormal"
internal const val SUBMIT = "insp.record.submit"
internal const val FINISH = "insp.task.complete"
internal const val BIND = "bind-nfc"

internal data class FieldPoint(
    val code: String?,
    val name: String,
)

internal data class Finding(
    val code: String,
    val name: String,
    val level: String,
)

internal data class FieldItem(
    val id: String,
    val version: Int,
    val name: String,
    val type: String,
    val states: List<String>,
    val points: List<FieldPoint>,
    val photoRule: String,
    val warnLow: String? = null,
    val warnHigh: String? = null,
    val alarmLow: String? = null,
    val alarmHigh: String? = null,
    val countLevel: String? = null,
    val findings: List<Finding> = emptyList(),
    val unit: String = "",
    val hint: String = "",
) {
    fun applies(state: String) = state != "UNDER_REPAIR" && state in states

    // 和 B03 CheckRules.measure 一致，等于边界不越限。计数 0 也须本人明确确认。
    fun level(answer: FieldAnswer): String? {
        val value = answer.value
        return when (type) {
            "OBSERVE" -> {
                when (value) {
                    "NORMAL" -> "NORMAL".takeIf { answer.finding == null }
                    "ABNORMAL" -> findings.singleOrNull { it.code == answer.finding }?.level
                    else -> null
                }
            }

            "MEASURE" -> {
                if (!decimal.matches(value)) return null
                val number = value.toBigDecimal()

                fun outside(
                    low: String?,
                    high: String?,
                ) = (low != null && number < low.toBigDecimal()) || (high != null && number > high.toBigDecimal())
                when {
                    outside(alarmLow, alarmHigh) -> "ALARM"
                    outside(warnLow, warnHigh) -> "WARN"
                    else -> "NORMAL"
                }
            }

            "COUNT" -> {
                if (value.isEmpty() || value.any { it !in '0'..'9' }) return null
                when (value.toIntOrNull()) {
                    null -> null
                    0 -> "NORMAL"
                    else -> countLevel
                }
            }

            "TEXT" -> {
                "NORMAL".takeIf { value.isNotBlank() && value.length <= FIELD_TEXT_LIMIT }
            }

            "PHOTO" -> {
                "NORMAL"
            }

            else -> {
                null
            }
        }
    }

    fun needsPhoto(answer: FieldAnswer) =
        type == "PHOTO" || photoRule == "ALWAYS" ||
            (photoRule == "ON_ABNORMAL" && level(answer)?.let { it != "NORMAL" } == true)

    private companion object {
        val decimal = Regex("-?[0-9]{1,12}(?:[.][0-9]{1,6})?")
    }
}

@Serializable
internal data class FieldAnswer(
    val value: String = "",
    val finding: String? = null,
    val photos: List<PlateMeta> = emptyList(),
) {
    override fun toString() = "测点采集"
}

internal fun markNormal(
    item: FieldItem,
    answer: FieldAnswer,
): FieldAnswer = if (item.type == "OBSERVE" && answer.value.isEmpty()) answer.copy(value = "NORMAL") else answer

internal data class FieldRow(
    val machine: String,
    val item: FieldItem,
    val point: FieldPoint,
    val previous: String?,
) {
    val key = "$machine/${item.id}/${point.code.orEmpty()}"
    val label = listOf(item.name, point.name).filter(String::isNotBlank).joinToString(" · ")

    fun missing(answer: FieldAnswer): String? =
        when {
            item.level(answer) == null -> "$label 请填写或确认"
            item.needsPhoto(answer) && answer.photos.isEmpty() -> "$label 缺少照片"
            else -> null
        }
}

internal data class FieldEquipment(
    val id: String,
    val version: Int,
    val title: String,
    val state: String,
    val rows: List<FieldRow>,
) {
    fun selected(capture: FieldCapture) = rows.filter { it.item.applies(capture.states[id] ?: state) }
}

@Serializable
internal data class FieldCapture(
    val tag: String? = null,
    val reason: String = "",
    val evidence: List<PlateMeta> = emptyList(),
    val states: Map<String, String> = emptyMap(),
    val answers: Map<String, FieldAnswer> = emptyMap(),
    val scannedAt: String? = null,
) {
    fun answer(row: FieldRow) = answers[row.key] ?: FieldAnswer()

    fun record(
        row: FieldRow,
        value: FieldAnswer,
    ) = copy(answers = answers + (row.key to value))

    fun photos() = evidence + answers.values.flatMap { it.photos }

    override fun toString() = "现场采集稿"
}

private fun photoRef(photo: PlateMeta) =
    buildJsonObject {
        put("fileId", photo.fileId)
        put("sha256", photo.sha256)
    }

private fun machinePayload(
    machine: FieldEquipment,
    input: FieldCapture,
    at: Instant,
) = buildJsonObject {
    put("equipmentId", machine.id)
    val state = input.states[machine.id] ?: machine.state
    put("state", state)
    if (state != machine.state) {
        check(setOf(machine.state, state) == setOf("RUNNING", "STANDBY"))
        putJsonObject("runEvent") {
            put("type", if (state == "RUNNING") "START" else "STOP")
            put("version", machine.version)
            put("confirmed", true)
        }
    }
    putJsonArray("readings") {
        for (row in machine.selected(input)) {
            val answer = input.answer(row)
            check(row.missing(answer) == null)
            add(
                buildJsonObject {
                    put("id", newId(at))
                    put("checkItemId", row.item.id)
                    row.point.code?.let { put("pointCode", it) }
                    when (row.item.type) {
                        "OBSERVE" -> {
                            put("observeResult", answer.value)
                            answer.finding?.let { put("phenomenonCode", it) }
                        }

                        "MEASURE" -> {
                            put("valueNum", JsonPrimitive(answer.value.toBigDecimal()))
                        }

                        "COUNT" -> {
                            put("valueInt", answer.value.toInt())
                        }

                        "TEXT" -> {
                            put("valueText", answer.value.trim())
                        }
                    }
                    if (answer.photos.isNotEmpty()) putJsonArray("photos") { answer.photos.forEach { add(photoRef(it)) } }
                },
            )
        }
    }
}

// 仅构造 63 的白名单。整点所用编号、状态、时间和附件顺序随后与原操作一起冻结。
internal fun fieldPayload(
    sheet: RouteSheet,
    action: String,
    seq: Int,
    input: FieldCapture,
    at: Instant,
): JsonObject =
    buildJsonObject {
        put("planVersion", sheet.planVersion)
        if (action == START || action == FINISH) {
            check(seq == 0 && action in sheet.actions && input == FieldCapture())
            return@buildJsonObject
        }
        val stop = sheet.stops.single { it.seq == seq }
        check(action in stop.actions)
        put("seq", seq)
        stop.point?.let { put("taskPointId", it) }
        when (action) {
            CHECK_IN -> {
                check(stop.point != null && input.tag != null && stop.tag == input.tag && input.photos().isEmpty())
                put("nfcUid", input.tag)
            }

            DAMAGE -> {
                check(
                    stop.point != null && input.reason.isNotBlank() && input.reason.length <= FIELD_TEXT_LIMIT &&
                        input.evidence.isNotEmpty(),
                )
                check(input.tag == null && input.answers.isEmpty())
                put("reason", input.reason.trim())
                putJsonArray("photos") { input.evidence.forEach { add(photoRef(it)) } }
            }

            SUBMIT -> {
                check(stop.machines.isNotEmpty() && input.evidence.isEmpty() && input.tag == null && input.scannedAt == null)
                check(input.states.keys.all { key -> stop.machines.any { it.id == key } })
                val keys = stop.machines.flatMap { it.selected(input) }.map { it.key }
                check(keys.distinct().size == keys.size && keys.containsAll(input.answers.keys))
                putJsonArray("machines") { stop.machines.forEach { add(machinePayload(it, input, at)) } }
            }

            else -> {
                error("当前没有该巡检操作")
            }
        }
    }

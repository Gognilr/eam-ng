@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.feature.inspection.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.plant.eam.app.feature.inspection.data.FieldAnswer
import com.plant.eam.app.feature.inspection.data.FieldEquipment
import com.plant.eam.app.feature.inspection.data.FieldItem
import com.plant.eam.app.feature.inspection.data.FieldRow
import com.plant.eam.app.feature.inspection.data.markNormal
import com.plant.eam.app.feature.verify.data.PlateMeta
import com.plant.eam.app.feature.verify.data.useLabels

private const val READING_INPUT_LENGTH = 20

@Composable
internal fun PointEditor(
    editor: FieldPage.Editor,
    model: InspectionViewModel,
) {
    val stop = editor.point
    FieldText("第 ${stop.seq} 点 · ${stop.name}", strong = true)
    if (editor.route.last
            ?.notice
            ?.contains("时间存疑") == true
    ) {
        FieldText("终端时间存疑，请核对原记录", warning = true)
    }
    if (editor.route.local) FieldText("仅保存本机采集稿 · 未办理", warning = true)
    if (editor.damage) {
        Damage(editor, model)
        return
    }
    val machine = stop.machines.getOrNull(editor.index)
    if (machine == null) {
        FieldText("未获下发的设备资料，请先同步", warning = true)
        return
    }
    val input = editor.capture
    val rows = machine.selected(input)
    key(editor.index) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                FieldText("设备 ${editor.index + 1}/${stop.machines.size} · ${machine.title}", strong = true)
                StateConfirmation(editor, machine, model.runAllowed)
                if (rows.isEmpty()) {
                    FieldText(if (machine.state == "UNDER_REPAIR") "检修中，跳过检查" else "当前状态无适用项")
                }
                if (rows.any { it.item.type == "OBSERVE" && input.answer(it).value.isEmpty() }) {
                    FieldButton("空白观察项全部正常", main = true) {
                        var next = input
                        for (row in rows.filter { it.item.type == "OBSERVE" }) {
                            next = next.record(row, markNormal(row.item, next.answer(row)))
                        }
                        editor.capture = next
                        editor.warning = null
                    }
                }
            }
            items(rows, key = { it.key }) { row ->
                Reading(row, editor, model)
            }
            item {
                HorizontalDivider()
                editor.warning?.let { FieldText(it, warning = true) }
                if (editor.index > 0) FieldButton("上一台") { editor.index-- }
                if (editor.index < stop.machines.lastIndex) {
                    FieldButton("下一台", main = true) {
                        val missing = rows.firstNotNullOfOrNull { it.missing(input.answer(it)) }
                        editor.warning = missing
                        if (missing == null || editor.route.local) editor.index++
                    }
                } else if (!editor.route.local) {
                    val events = input.states.size
                    if (events > 0) FieldText("本点含 $events 台已确认启停，将随读数一并登记", warning = true)
                    FieldButton("提交本点 · ${stop.machines.size} 台", main = true) {
                        for ((index, device) in stop.machines.withIndex()) {
                            val missing = device.selected(input).firstNotNullOfOrNull { it.missing(input.answer(it)) }
                            if (missing != null) {
                                editor.index = index
                                editor.warning = missing
                                return@FieldButton
                            }
                        }
                        model.save(editor, false)
                    }
                }
                FieldButton("仅存本机，待核对", main = editor.route.local) { model.save(editor, true) }
            }
        }
    }
}

@Composable
private fun StateConfirmation(
    editor: FieldPage.Editor,
    machine: FieldEquipment,
    canRun: Boolean,
) {
    val input = editor.capture
    val state = input.states[machine.id] ?: machine.state
    FieldText("系统状态 · ${useLabels[machine.state] ?: machine.state}，一致时无需更改")
    if (editor.route.local || !canRun || machine.state !in setOf("RUNNING", "STANDBY")) return
    var confirm by remember { mutableStateOf(false) }
    val target = if (state == "RUNNING") "STANDBY" else "RUNNING"
    val event = if (target == "RUNNING") "启动" else "停机"
    val changed = state != machine.state
    if (changed) FieldText("已确认现场为 ${useLabels[state]}，交点后核对启停结果", warning = true)
    if (!confirm) {
        FieldButton(if (changed) "撤回本次启停确认" else "状态不符 · 登记$event") { confirm = true }
    } else {
        FieldText("请确认现场为 ${useLabels[target]}。将清除本台未交读数并重新筛选项目。", warning = true)
        FieldButton(if (changed) "确认沿用系统状态" else "确认$event") {
            val states = if (changed) input.states - machine.id else input.states + (machine.id to target)
            editor.capture = input.copy(states = states, answers = input.answers - machine.rows.map { it.key }.toSet())
            editor.warning = null
            confirm = false
        }
        FieldButton("取消") { confirm = false }
    }
}

@Composable
private fun Damage(
    editor: FieldPage.Editor,
    model: InspectionViewModel,
) {
    val input = editor.capture
    var other by remember { mutableStateOf(input.reason.isNotEmpty() && input.reason !in listOf("标签损坏", "标签丢失")) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            FieldText("标签异常 · 现场照片和说明均必填", strong = true)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (reason in listOf("标签损坏", "标签丢失", "其他")) {
                    FieldButton(reason, Modifier.weight(1f), main = input.reason == reason || (other && reason == "其他")) {
                        other = reason == "其他"
                        editor.capture = input.copy(reason = if (other) "" else reason)
                        editor.warning = null
                    }
                }
            }
            if (other) {
                OutlinedTextField(
                    value = input.reason,
                    onValueChange = { editor.capture = input.copy(reason = it.take(500)) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("现场说明") },
                )
            }
            Photos(editor, model, null, input.evidence) { editor.capture = input.copy(evidence = it) }
            editor.warning?.let { FieldText(it, warning = true) }
            val local = editor.route.local
            FieldButton(if (local) "保留现场凭据并采集" else "提交异常凭据并打卡", main = true) { model.save(editor, local) }
        }
    }
}

@Composable
private fun Reading(
    row: FieldRow,
    editor: FieldPage.Editor,
    model: InspectionViewModel,
) {
    val answer = editor.capture.answer(row)
    val item = row.item
    val level = item.level(answer)
    val background =
        when (level) {
            "WARN" -> Color(0xFFFBF1DA)
            "ALARM", "URGENT" -> Color(0xFFB3261E).copy(alpha = 0.09f)
            else -> Color.Transparent
        }

    fun change(next: FieldAnswer) {
        editor.capture = editor.capture.record(row, next)
        editor.warning = null
    }
    HorizontalDivider()
    Column(Modifier.fillMaxWidth().background(background).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FieldText("${row.label} · v${item.version}", strong = true)
        if (item.hint.isNotBlank()) FieldText(item.hint)
        when (item.type) {
            "OBSERVE" -> {
                Observation(item, answer, ::change)
            }

            "MEASURE", "COUNT" -> {
                FieldText("上次 · ${row.previous ?: "暂无可见读数"}")
                if (item.type == "MEASURE") {
                    Limits(item)
                    ValuePad(answer.value, item.unit, decimal = true) { change(answer.copy(value = it)) }
                } else {
                    Counter(answer.value, item.unit) { change(answer.copy(value = it)) }
                }
            }

            "TEXT" -> {
                OutlinedTextField(
                    value = answer.value,
                    onValueChange = { change(answer.copy(value = it.take(500))) },
                    label = { Text("本次记录") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        when (level) {
            "WARN" -> {
                Text("△ 预警 · 请复核现场", color = Color(0xFF8A5A00), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            }

            "ALARM" -> {
                FieldText("▲ 报警 · 请核对并按现场规定处置", warning = true)
            }

            "URGENT" -> {
                FieldText("▲ 紧急 · 请按现场规定立即通知，记录不能替代上报", warning = true)
            }

            null -> {
                if (answer.value.isNotEmpty()) {
                    FieldText(if (item.type == "OBSERVE") "请选择异常现象" else "请核实读数、精度或内容", warning = true)
                }
            }
        }
        if (item.needsPhoto(answer) || answer.photos.isNotEmpty()) {
            FieldText(if (item.needsPhoto(answer)) "需拍照留据" else "已附现场照片")
            Photos(editor, model, row, answer.photos) { change(answer.copy(photos = it)) }
        }
    }
}

@Composable
private fun Observation(
    item: FieldItem,
    answer: FieldAnswer,
    change: (FieldAnswer) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FieldButton("正常", Modifier.weight(1f), main = answer.value == "NORMAL") {
            change(answer.copy(value = "NORMAL", finding = null))
        }
        FieldButton("异常", Modifier.weight(1f), main = answer.value == "ABNORMAL") {
            change(answer.copy(value = "ABNORMAL"))
        }
    }
    if (answer.value == "ABNORMAL") {
        if (item.findings.isEmpty()) FieldText("没有可选现象，请联系设备员核实标准", warning = true)
        item.findings.forEach { finding ->
            FieldButton(finding.name, main = finding.code == answer.finding) { change(answer.copy(finding = finding.code)) }
        }
    }
}

@Composable
private fun Limits(item: FieldItem) {
    fun range(
        label: String,
        low: String?,
        high: String?,
    ): String? =
        when {
            low != null && high != null -> "$label $low 至 $high 之外"
            low != null -> "$label 低于 $low"
            high != null -> "$label 高于 $high"
            else -> null
        }
    val warn = range("预警", item.warnLow, item.warnHigh)
    val alarm = range("报警", item.alarmLow, item.alarmHigh)
    FieldText(listOfNotNull(warn, alarm).joinToString(" · ").ifEmpty { "未设限值" })
}

@Composable
private fun Counter(
    value: String,
    unit: String,
    change: (String) -> Unit,
) {
    val number = value.toIntOrNull() ?: 0
    ValuePad(value, unit, decimal = false, change = change)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FieldButton("减一", Modifier.weight(1f), enabled = number > 0) { change((number - 1).toString()) }
        FieldButton("确认 0", Modifier.weight(1f), main = value == "0") { change("0") }
        FieldButton("加一", Modifier.weight(1f), enabled = number < Int.MAX_VALUE) { change((number + 1).toString()) }
    }
}

@Composable
private fun ValuePad(
    value: String,
    unit: String,
    decimal: Boolean,
    change: (String) -> Unit,
) {
    var show by remember { mutableStateOf(false) }
    val display = if (decimal) "未填写" else "0 · 待确认"
    Text("${value.ifEmpty { display }} $unit", fontSize = 24.sp, fontWeight = FontWeight.Bold)
    FieldButton(if (show) "收起键盘" else "输入本次读数") { show = !show }
    if (!show) return
    for (line in listOf("123", "456", "789", if (decimal) "-0." else " 0 ")) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (digit in line) {
                if (digit == ' ') continue
                FieldButton(digit.toString(), Modifier.weight(1f)) {
                    when {
                        digit == '-' -> change(if (value.startsWith("-")) value.drop(1) else "-$value")
                        digit == '.' && '.' !in value -> change(if (value.isEmpty() || value == "-") "${value}0." else "$value.")
                        digit.isDigit() && value.length < READING_INPUT_LENGTH -> change(value + digit)
                    }
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FieldButton("清空", Modifier.weight(1f)) { change("") }
        FieldButton("退一位", Modifier.weight(1f)) { change(value.dropLast(1)) }
        FieldButton("完成", Modifier.weight(1f), main = true) { show = false }
    }
}

@Composable
private fun Photos(
    editor: FieldPage.Editor,
    model: InspectionViewModel,
    row: FieldRow?,
    photos: List<PlateMeta>,
    update: (List<PlateMeta>) -> Unit,
) {
    if (model.person.isBlank()) {
        FieldText("无法核实水印人员，请联网核实身份", warning = true)
    } else {
        FieldButton("拍摄现场照片") { model.camera(editor, row) }
    }
    photos.forEachIndexed { index, photo ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FieldButton("查看照片 ${index + 1}", Modifier.weight(1f)) { model.preview(editor, photo) }
            FieldButton("移除", Modifier.weight(1f)) { update(photos - photo) }
        }
    }
}

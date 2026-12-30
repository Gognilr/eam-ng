@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.feature.inspection.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.plant.eam.app.generated.model.AnomalyTarget
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime

@Composable
internal fun AnomalyEditor(
    editor: AnomalyPage.Editor,
    model: AnomalyViewModel,
    now: Instant,
) {
    val handling = editor.detail != null
    val urgent = editor.level == "URGENT" && !handling
    val needsEvidence = editor.action == "onsite-fixed"
    val ready = handling || (editor.local && editor.code.isNotBlank()) || editor.target != null
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (editor.local) FieldText("仅保存在本机，未上报、未通知。联网后须重新核实现场。", warning = true)
        if (urgent) FieldText("紧急异常请同时电话通知，登记不能确认抢修、隐患或通知已送达。", strong = true, warning = true)
        if (handling) {
            FieldText("${actionText[editor.action.orEmpty()]} · ${editor.document}", strong = true)
            FieldText(editor.subject)
            if (needsEvidence) FieldText("请拍摄处理后的现场并填写处理说明。")
            if (editor.action == "observe") ObservationTime(editor.until, now) { model.edit(editor.copy(until = it)) }
        } else {
            FieldText(if (urgent) "紧急上报" else "手工上报", strong = true)
            val target = editor.target
            if (target == null) {
                val editable = editor.photos.isEmpty()
                if (urgent) {
                    FieldButton(if (editor.location) "改报设备" else "仅有位置位号", enabled = editable) {
                        model.edit(editor.copy(location = !editor.location, code = ""))
                    }
                }
                FieldButton(if (urgent) "扫描设备或位置码" else "扫描设备码", enabled = editable) { model.scan(editor) }
                OutlinedTextField(
                    editor.code,
                    { model.edit(editor.copy(code = it)) },
                    Modifier.fillMaxWidth(),
                    enabled = editable,
                    label = { Text(if (editor.location) "位置位号" else "设备编码") },
                    singleLine = true,
                )
                if (!editor.local) {
                    FieldButton("核对现场对象", main = true, enabled = editor.code.isNotBlank()) { model.resolve(editor) }
                }
            } else {
                FieldText("${target.code} · ${target.name}", strong = true)
                FieldButton("更换对象并清空填写内容") { model.edit(AnomalyPage.Editor(level = editor.level)) }
                TargetChoices(editor, target, model)
            }
            if (ready && !editor.location) {
                FieldText("上报级别 · ${grade(editor.level)}")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("WARN", "ALARM", "URGENT").forEach { level ->
                        FieldButton(grade(level), Modifier.weight(1f), main = level == editor.level) {
                            model.edit(editor.copy(level = level))
                        }
                    }
                }
            }
        }
        if (ready) {
            HorizontalDivider()
            OutlinedTextField(
                editor.description,
                { model.edit(editor.copy(description = it)) },
                Modifier.fillMaxWidth(),
                label = { Text(if (handling) "处置说明" else "现场说明") },
                minLines = 2,
            )
            if (model.person.isNotBlank() && editor.subject.isNotBlank()) {
                FieldButton("拍摄现场照片 · 已选 ${editor.photos.size} 张") { model.camera(editor) }
            } else {
                FieldText("人员或现场对象未核实，无法添加水印照片。", warning = true)
            }
            editor.photos.forEachIndexed { index, photo ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FieldButton("预览照片 ${index + 1}", Modifier.weight(1f)) { model.preview(photo) }
                    FieldButton("取消选用", Modifier) { model.edit(editor.copy(photos = editor.photos - photo)) }
                }
            }
            val canSubmit =
                when {
                    !handling -> editor.description.isNotBlank() && (editor.item?.points.isNullOrEmpty() || editor.point != null)
                    needsEvidence -> editor.photos.isNotEmpty() && editor.description.isNotBlank()
                    editor.action == "observe" -> editor.until?.toInstant()?.isAfter(now) == true
                    else -> true
                }
            val label =
                when {
                    editor.local -> "仅存本机采集稿"
                    handling -> "确认${actionText[editor.action.orEmpty()]}"
                    urgent -> "登记紧急异常"
                    else -> "提交异常"
                }
            FieldButton(label, main = true, enabled = canSubmit) { model.submit(editor) }
        }
    }
}

@Composable
private fun TargetChoices(
    editor: AnomalyPage.Editor,
    target: AnomalyTarget,
    model: AnomalyViewModel,
) {
    var items by remember(target) { mutableStateOf(false) }
    var phenomena by remember(target) { mutableStateOf(false) }
    if (!target.items.isNullOrEmpty()) {
        FieldButton("检查项 · ${editor.item?.name ?: "非检查项上报"}") { items = !items }
        if (items) {
            FieldButton("不关联检查项") {
                items = false
                model.edit(editor.copy(item = null, point = null, phenomenon = null))
            }
            target.items.orEmpty().forEach { item ->
                FieldButton(item.name.orEmpty()) {
                    items = false
                    model.edit(editor.copy(item = item, point = null, phenomenon = null))
                }
            }
        }
        editor.item?.points.orEmpty().forEach { point ->
            FieldButton("测点 · ${point.name} · ${point.code}", main = editor.point == point.code) {
                model.edit(editor.copy(point = point.code))
            }
        }
    }
    if (!target.phenomena.isNullOrEmpty()) {
        val current = target.phenomena.orEmpty().firstOrNull { it.code == editor.phenomenon }
        FieldButton("现象 · ${current?.name ?: "其他，填写现场说明"}") { phenomena = !phenomena }
        if (phenomena) {
            FieldButton("其他，填写现场说明") {
                phenomena = false
                model.edit(editor.copy(phenomenon = null))
            }
            target.phenomena.orEmpty().forEach { option ->
                FieldButton(option.name.orEmpty()) {
                    phenomena = false
                    val level = if (editor.level == "URGENT") "URGENT" else option.defaultLevel?.value ?: editor.level
                    model.edit(editor.copy(phenomenon = option.code, level = level))
                }
            }
        }
    }
}

@Composable
private fun ObservationTime(
    value: OffsetDateTime?,
    now: Instant,
    select: (OffsetDateTime) -> Unit,
) {
    val context = LocalContext.current
    var choosing by remember { mutableStateOf(false) }
    var day by remember { mutableStateOf<LocalDate?>(null) }
    FieldButton(value?.let { "观察至 ${moment(it)} · 更改" } ?: "选择观察截止日期与时间（厂区时间）") {
        choosing = true
    }
    if (choosing) {
        DisposableEffect(day) {
            val start = (value?.toInstant() ?: now).atZone(siteZone)
            val date = day
            val dialog =
                if (date == null) {
                    DatePickerDialog(
                        context,
                        { _, year, month, d -> day = LocalDate.of(year, month + 1, d) },
                        start.year,
                        start.monthValue - 1,
                        start.dayOfMonth,
                    )
                } else {
                    TimePickerDialog(
                        context,
                        { _, h, m ->
                            select(date.atTime(h, m).atZone(siteZone).toOffsetDateTime())
                            day = null
                            choosing = false
                        },
                        start.hour,
                        start.minute,
                        true,
                    )
                }
            dialog.setOnCancelListener {
                day = null
                choosing = false
            }
            dialog.show()
            onDispose { dialog.dismiss() }
        }
    }
    if (value != null && !value.toInstant().isAfter(now)) FieldText("请选择将来的复查时间。", warning = true)
}

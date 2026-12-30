package com.plant.eam.app.feature.inspection.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.plant.eam.app.feature.inspection.data.RepairInput
import com.plant.eam.app.feature.inspection.data.executionLabels
import com.plant.eam.app.feature.verify.data.PlateMeta
import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.CompletionLog
import com.plant.eam.app.generated.model.ExecutionInput
import com.plant.eam.app.generated.model.ExecutionView
import com.plant.eam.app.generated.model.RepairRecord
import com.plant.eam.app.generated.model.SideReturnLog
import com.plant.eam.app.generated.model.SideUsageLog
import com.plant.eam.app.generated.model.UsedSideItem
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

private val supplySources = mapOf("SIDE" to "车间机旁", "WAREHOUSE" to "仓储部", "SERVICE" to "运维自有")

@Composable
private fun workField(
    label: String,
    value: String,
    change: (String) -> Unit,
) {
    OutlinedTextField(value, { change(it.take(500)) }, Modifier.fillMaxWidth(), label = { Text(label) })
}

@Composable
internal fun localWorkNote(send: (RepairInput) -> Unit) {
    var number by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    FieldText("离线仅采集。开工、恢复和提交须联网。", warning = true)
    workField("原工单号", number) { number = it }
    workField("现场工作、领退与装用记录", note) { note = it }
    FieldButton("仅保存本人本机待核记录", enabled = number.isNotBlank() && note.isNotBlank()) {
        send(RepairInput(number.trim(), "collect-work", note.trim()))
    }
}

private fun siteMoment(value: String) =
    LocalDateTime.parse(value.trim().replace(' ', 'T')).atZone(ZoneId.of("Asia/Shanghai")).toOffsetDateTime()

@Composable
internal fun executionForm(
    view: ExecutionView,
    initial: String,
    scan: String?,
    photo: PlateMeta?,
    arrive: () -> Unit,
    capture: (String) -> Unit,
    open: (UUID) -> Unit,
    preview: (UUID) -> Unit,
    send: (RepairInput) -> Unit,
) {
    var action by remember(view) { mutableStateOf(initial) }
    var find by remember(view) { mutableStateOf("") }
    val actions = view.availableActions.orEmpty().filter { it in executionLabels }
    val version = checkNotNull(view.version)
    FieldText(listOfNotNull(view.number, workStates[view.status], view.equipmentCode, view.tag).joinToString(" · "), strong = true)
    view.finishDueAt?.let { FieldText("完成截止 " + moment(it)) }
    view.notice?.let { FieldText(it, warning = true) }
    view.completion?.current?.let { FieldText("本轮登记停机 " + it.minutes + " 分钟") }
    view.quality.orEmpty().forEach { q ->
        FieldText(listOfNotNull(q.kind, q.title, q.result ?: "待核", q.measurement).joinToString(" · "))
    }
    if (action !in actions) {
        actions.forEach { op ->
            FieldButton(executionLabels.getValue(op)) {
                when (op) {
                    "arrive" -> arrive()
                    "record-completion", "outsource" -> capture(op)
                    else -> action = op
                }
            }
        }
    } else {
        var text by remember(action) { mutableStateOf("") }
        var part by remember(action) { mutableStateOf("") }
        var mode by remember(action) { mutableStateOf("") }
        var cause by remember(action) { mutableStateOf("") }
        var measure by remember(action) { mutableStateOf("") }
        var status by remember(action) { mutableStateOf("") }
        var source by remember(action) { mutableStateOf("") }
        var original by remember(action) { mutableStateOf<UUID?>(null) }
        var selected by remember(action) { mutableStateOf<UUID?>(null) }
        var qty by remember(action) { mutableStateOf("") }
        var from by remember(action) { mutableStateOf("") }
        var until by remember(action) { mutableStateOf("") }
        var newFact by remember(action) { mutableStateOf<Boolean?>(null) }
        var error by remember(action) { mutableStateOf(false) }
        val issue = action in setOf("issue", "prepare-parts")
        val linked = action in setOf("handover", "use", "reverse-use", "replace-part", "return-stock")
        val direct = action == "record-side-materials"
        val returning = action == "record-side-return"
        val finishing = action in setOf("complete", "complete-temporary")
        val position = view.positions.orEmpty().firstOrNull { it.itemId == selected }
        val photoId = photo?.let { UUID.fromString(it.fileId) }
        FieldText(executionLabels.getValue(action), strong = true)
        if (action == "arrive") FieldText(scan ?: "未识别设备，请重新扫码", warning = scan == null)
        if (action == "suspend") {
            view.reasons.orEmpty().forEach { reason ->
                FieldButton(reason.name.orEmpty(), main = text == reason.code) { text = reason.code.orEmpty() }
            }
        }
        if (action == "qc") {
            view.quality.orEmpty().filter { it.recordable == true }.forEach { item ->
                val title = if (item.kind == "W") "见证人未到" else "实测记录"
                FieldButton(title + " · " + item.title, main = original == item.id) { original = item.id }
            }
        }
        if (issue) {
            supplySources.forEach { (code, name) ->
                FieldButton(name, main = source == code) {
                    source = code
                    selected = null
                }
            }
            if (source.isNotEmpty() && source != "SIDE") {
                workField("物料与规格", part) { part = it }
                workField("单位", mode) { mode = it }
                workField("来源单号与行号", cause) { cause = it }
            }
        }
        if (direct || (issue && source == "SIDE")) {
            workField("查找库别、物料或编码", find) { find = it }
            view.positions
                .orEmpty()
                .filter { p ->
                    listOfNotNull(p.storeName, p.code, p.name).any { find in it }
                }.forEach { p ->
                    FieldButton("${p.storeName} · ${p.name} · ${p.quantity} ${p.unit}", main = selected == p.itemId) { selected = p.itemId }
                }
        }
        if (direct) {
            FieldText("只登记未提前领用的物料。保留原行，完工时扣库。")
            workField("装用部位", part) { part = it }
            view.priorUsage
                ?.lines
                .orEmpty()
                .forEach { FieldText("${it.part} × ${it.quantity}") }
        }
        if (linked) {
            val parent = if (action in setOf("reverse-use", "replace-part")) "use" else "issue"
            view.movements.orEmpty().filter { it.action == parent && it.remaining?.signum() == 1 }.forEach { row ->
                FieldButton("${row.fact?.name} · 余 ${row.remaining} · " + moment(row.at), main = original == row.id) { original = row.id }
            }
        }
        if (returning) {
            view.returnable.orEmpty().forEach { row ->
                FieldButton("${row.name} · ${row.part} · 可退 ${row.remaining}", main = original == row.lineId) { original = row.lineId }
            }
        }
        if (linked || issue || direct || returning) workField("数量", qty) { qty = it }
        if (action == "record-completion") {
            FieldText("已采集完工照片，按厂区时间填写实际起止分钟。")
            workField("停机起 YYYY-MM-DD HH:mm", from) { from = it }
            workField("停机止 YYYY-MM-DD HH:mm", until) { until = it }
        }
        if (action == "outsource") {
            view.companies.orEmpty().forEach { c ->
                FieldButton(c.name.orEmpty(), main = original == c.id) { original = c.id }
            }
            workField("附件清单", part) { part = it }
            workField("预计返厂 YYYY-MM-DD", until) { until = it }
            FieldText("已采集照片。外修登记不能代替出厂放行。")
        }
        if (finishing) {
            view.parts.orEmpty().forEach { p ->
                FieldButton(p.name.orEmpty(), main = part == p.name) { part = p.name.orEmpty() }
            }
            workField("部位", part) { part = it }
            workField("故障模式", mode) { mode = it }
            workField("原因", cause) { cause = it }
            workField("实际措施", measure) { measure = it }
            mapOf("GOOD" to "完好", "DEFECTIVE" to "有缺陷", "BAD" to "不良").forEach { (key, label) ->
                FieldButton(label, main = status == key) { status = key }
            }
            if (action == "complete-temporary") {
                FieldButton("新处理并建跟踪单", main = newFact == true) {
                    newFact = true
                    original = null
                }
                view.links.orEmpty().filter { it.parent == false }.forEach { link ->
                    FieldButton("沿用 " + link.docNo, main = link.factId == original) {
                        newFact = false
                        original = link.factId
                    }
                }
            }
        }
        if (action !in setOf("arrive", "record-completion", "suspend", "resume") && !finishing && !issue && !direct) {
            workField(
                when (action) {
                    "start" -> "外部许可编号或依据（按适用要求）"
                    "use" -> "实际装用部位"
                    "replace-part" -> "更换部位与拆装说明"
                    "outsource" -> "送修内容"
                    else -> "本次记录、意见或依据"
                },
                text,
            ) { text = it }
        }
        if (error) FieldText("请核对原行、必填项、实际时间和数量。", warning = true)
        FieldButton("在线确认" + executionLabels.getValue(action), main = true) {
            val request =
                runCatching {
                    val body = ExecutionInput(version, text = text.trim().ifEmpty { null })
                    val input =
                        when {
                            action == "arrive" -> {
                                body.copy(text = checkNotNull(scan))
                            }

                            action == "record-completion" -> {
                                val start = siteMoment(from)
                                val end = siteMoment(until)
                                require(end > start)
                                body.copy(completion = CompletionLog(version, checkNotNull(photoId), start, end), photoHash = photo?.sha256)
                            }

                            action == "outsource" -> {
                                body.copy(
                                    photoId = checkNotNull(photoId),
                                    photoHash = photo?.sha256,
                                    expectedBack = LocalDate.parse(until),
                                    companyId = checkNotNull(original),
                                    accessories = part.trim().also { require(it.isNotEmpty()) },
                                )
                            }

                            finishing -> {
                                require(listOf(part, mode, cause, measure, status).none { it.isBlank() })
                                val temp = action == "complete-temporary"
                                if (temp) require(newFact != null && (newFact == true || original != null))
                                body.copy(
                                    repair = RepairRecord(part, mode, cause, measure, if (temp) "TEMPORARY" else "FULL", status),
                                    newFact = newFact,
                                    original = original,
                                )
                            }

                            issue -> {
                                require(source in supplySources)
                                if (source == "SIDE") {
                                    checkNotNull(position)
                                } else {
                                    require(part.isNotBlank() && mode.isNotBlank() && (action != "issue" || cause.isNotBlank()))
                                }
                                body.copy(
                                    source = source,
                                    storeId = position?.storeId,
                                    itemId = position?.itemId,
                                    quantity = qty.toBigDecimal(),
                                    name = part,
                                    unit = mode,
                                    reference = cause,
                                )
                            }

                            direct -> {
                                require(part.isNotBlank() || position == null)
                                val retained = view.priorUsage?.lines.orEmpty()
                                val lines =
                                    if (position == null && qty.isBlank() && part.isBlank()) {
                                        retained
                                    } else {
                                        retained +
                                            UsedSideItem(
                                                checkNotNull(position?.storeId),
                                                checkNotNull(position?.itemId),
                                                part,
                                                qty.toBigDecimal(),
                                            )
                                    }
                                require(lines.isNotEmpty())
                                body.copy(usage = SideUsageLog(version, lines))
                            }

                            returning -> {
                                body.copy(returned = SideReturnLog(version, checkNotNull(original), qty.toBigDecimal(), text))
                            }

                            linked -> {
                                body.copy(original = checkNotNull(original), quantity = qty.toBigDecimal())
                            }

                            action == "qc" -> {
                                body.copy(original = checkNotNull(original))
                            }

                            else -> {
                                body
                            }
                        }
                    if (linked || returning || action in setOf("log", "feedback", "suspend", "accept", "accept-fail", "outsource", "qc")) {
                        require(text.isNotBlank())
                    }
                    val encoded = Serializer.kotlinxSerializationJson.encodeToString(ExecutionInput.serializer(), input)
                    val images = if (input.photoHash == null) emptyList() else listOfNotNull(photo)
                    RepairInput(checkNotNull(view.id).toString(), action, text, version, photos = images, execution = encoded)
                }.getOrNull()
            if (request == null) error = true else send(request)
        }
        FieldButton("取消本次填写") { action = "" }
    }
    HorizontalDivider()
    FieldText("原件和用料", strong = true)
    view.unavailable.orEmpty().forEach { FieldText(it) }
    view.parts.orEmpty().forEach { FieldText("适配件 · ${it.name} · ${it.code.orEmpty()} · ${it.unit.orEmpty()}") }
    view.positions.orEmpty().forEach { p ->
        FieldText("${p.storeName} · ${p.name} · ${p.quantity ?: "待核"} ${p.unit} · " + moment(p.changedAt))
    }
    view.movements.orEmpty().forEach { row ->
        val fact = row.fact
        val extra = if (row.action == "issue") " · 净耗 ${row.net} · 余 ${row.remaining}" else ""
        FieldText("${executionLabels[row.action] ?: row.action} · ${supplySources[fact?.source]} · ${fact?.name} × ${fact?.quantity}$extra")
    }
    view.directUsage.orEmpty().forEach { FieldText("直接领用 · ${it.name} · ${it.part} · 净耗 ${it.net} ${it.unit}") }
    view.history.orEmpty().forEach { step ->
        step.record?.let { r -> FieldText(listOf(r.part, r.mode, r.cause, r.measure).joinToString(" · ")) }
    }
    if (!view.acceptance.isNullOrEmpty()) {
        view.completion?.photos.orEmpty().forEach { file ->
            file.id?.let { id -> FieldButton("查看完工原件 " + file.name) { preview(id) } }
        }
    }
    view.acceptance.orEmpty().forEach { step ->
        FieldText("第 ${step.roundNumber} 轮 · ${step.level} 级 · ${step.name} · ${executionLabels[step.result] ?: "无结论"}")
        step.opinion?.let { FieldText(it + " " + step.ratings.orEmpty().joinToString(" / ")) }
    }
    view.links.orEmpty().forEach { link ->
        link.orderId?.let { order -> FieldButton("查关联工单 " + link.docNo) { open(order) } }
    }
}

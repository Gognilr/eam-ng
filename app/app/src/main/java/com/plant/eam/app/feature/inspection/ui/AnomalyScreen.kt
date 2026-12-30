@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.feature.inspection.ui

import android.app.Activity
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.plant.eam.app.EamApplication
import com.plant.eam.app.QrScanScreen
import com.plant.eam.app.device.FieldPhotoCapture
import com.plant.eam.app.device.WatermarkLocation
import com.plant.eam.app.feature.inspection.data.HANDLE
import com.plant.eam.app.feature.inspection.data.InspectionEntry
import com.plant.eam.app.feature.inspection.data.InspectionTicket
import com.plant.eam.app.feature.inspection.data.URGENT
import com.plant.eam.app.feature.inspection.data.WORK_VIEW
import com.plant.eam.app.feature.inspection.data.description
import com.plant.eam.app.feature.inspection.data.mobileHandling
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.generated.model.AnomalyBranch
import com.plant.eam.app.generated.model.AnomalySummary
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

internal val siteZone = ZoneId.of("Asia/Shanghai")
private val siteTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(siteZone)

internal fun moment(time: OffsetDateTime?) = time?.let(siteTime::format) ?: "时间待核对"

internal fun grade(level: String?) =
    when (level) {
        "URGENT" -> "紧急"
        "ALARM" -> "报警"
        "WARN" -> "预警"
        "NORMAL" -> "正常"
        else -> "待核对"
    }

private val states =
    mapOf(
        "PENDING" to "待处置",
        "OBSERVING" to "观察中",
        "HANDLING" to "处置中",
        "ELIMINATED" to "已消除",
        "CLOSED" to "已关闭",
        "INVALID" to "误报作废",
    )

internal val actionText =
    mapOf(
        "onsite-fixed" to "现场已处理",
        "observe" to "列入观察",
        "recheck-ok" to "复查正常",
        "to-repair" to "转报修",
        "invalidate" to "标记误报",
        "RAISED" to "首次发现",
        "FOUND" to "再次发现",
        "RECHECK_BAD" to "复查仍异常",
        "OBSERVE_DUE" to "观察到期",
        "OVERDUE" to "超时升级",
        "LINK_WO" to "关联工单",
        "LINK_HAZARD" to "关联隐患",
        "STATE_WO" to "工单反馈",
        "STATE_HAZARD" to "隐患反馈",
    )

@Composable
internal fun AnomalyScreen(
    app: EamApplication,
    ticket: InspectionTicket,
    urgent: Boolean,
    initial: UUID?,
    work: (UUID) -> Unit,
    exit: () -> Unit,
) {
    val activity = LocalContext.current as Activity
    val lifecycle = (activity as LifecycleOwner).lifecycle
    val scope = rememberCoroutineScope()
    val model = remember { AnomalyViewModel(app, ticket, scope) }
    var foreground by remember { mutableStateOf(lifecycle.currentState == Lifecycle.State.RESUMED) }
    var now by remember { mutableStateOf(app.clock.instant()) }
    var remaining by remember { mutableStateOf(app.sessionRemainingMillis()) }

    fun leave() {
        model.close()
        exit()
    }

    BackHandler { model.back(::leave) }
    DisposableEffect(model) {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val prior = activity.window.attributes.flags and secure != 0
        activity.window.addFlags(secure)
        model.visible(foreground)
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        model.visible(true)
                        foreground = true
                    }

                    Lifecycle.Event.ON_PAUSE -> {
                        foreground = false
                        model.visible(false)
                    }

                    Lifecycle.Event.ON_STOP -> {
                        leave()
                    }

                    else -> {
                        Unit
                    }
                }
            }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            model.close()
            if (!prior) activity.window.clearFlags(secure)
        }
    }
    LaunchedEffect(model) {
        var entered = false
        while (model.active()) {
            if (!entered && foreground) {
                entered = true
                if (initial != null) {
                    model.open(initial)
                } else if (urgent) {
                    model.begin(true)
                } else {
                    model.home()
                }
            }
            now = app.clock.instant()
            remaining = app.sessionRemainingMillis()
            delay(1000)
        }
        leave()
    }
    if (!foreground || !model.active()) return
    Surface(Modifier.fillMaxSize(), color = Color(0xFFF8F7F3), contentColor = Color(0xFF1C1D1A)) {
        Column(
            Modifier
                .safeDrawingPadding()
                .imePadding()
                .widthIn(max = 720.dp)
                .fillMaxSize()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldButton("返回", Modifier) { model.back(::leave) }
                Column(Modifier.weight(1f)) {
                    FieldText("巡检异常与复查", strong = true)
                    val idle = remaining
                    if (idle != null && ticket.registration.mode == TerminalMode.SHARED) {
                        FieldText("共用终端 · 剩余 ${idle.coerceAtLeast(0) / 1000} 秒")
                    }
                }
            }
            if (model.warning.isNotBlank()) FieldText(model.warning, warning = true)
            when (val page = model.page) {
                AnomalyPage.Busy -> {
                    FieldText("正在核对本人、本机资料和原操作…")
                }

                is AnomalyPage.Home -> {
                    key(page) { AnomalyHome(page, model, now) }
                }

                is AnomalyPage.Detail -> {
                    key(page) { AnomalyDetails(page, model, work) }
                }

                is AnomalyPage.Editor -> {
                    AnomalyEditor(page, model, now)
                }

                is AnomalyPage.Notice -> {
                    FieldText(page.message, warning = true)
                    FieldButton("回到异常与本机回执") { model.home() }
                }

                is AnomalyPage.Receipt -> {
                    Operation(page.entry, model, now)
                    FieldButton("回到异常与本机回执") { model.home() }
                }

                is AnomalyPage.Scan -> {
                    QrScanScreen(
                        { model.back(::leave) },
                        { model.scanned(page, null) },
                        { model.scanned(page, it) },
                    )
                }

                is AnomalyPage.Camera -> {
                    var failed by remember(page) { mutableStateOf(false) }
                    val editor = page.editor
                    if (failed) {
                        FieldText("相机或水印不可用，请返回重拍", warning = true)
                    } else {
                        CameraPermissionGate {
                            FieldPhotoCapture(
                                app.clock,
                                WatermarkLocation.Inspection(editor.document, editor.subject),
                                model.person,
                                editor.document,
                                "巡检异常",
                                { at, jpeg -> model.capture(page, at, jpeg) },
                                { failed = true },
                            )
                        }
                    }
                }

                is AnomalyPage.Preview -> {
                    val bitmap = remember(page) { BitmapFactory.decodeByteArray(page.bytes, 0, page.bytes.size) }
                    if (bitmap == null) {
                        FieldText("照片无法读取", warning = true)
                    } else {
                        Image(bitmap.asImageBitmap(), "异常现场照片", Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun Operation(
    entry: InspectionEntry,
    model: AnomalyViewModel,
    now: Instant,
) {
    val kind =
        when (entry.action) {
            HANDLE -> "处置"
            URGENT -> "紧急异常"
            else -> "上报"
        }
    FieldText(
        "$kind · ${entry.referenceCode ?: entry.entity.takeLast(8)} · ${siteTime.format(Instant.parse(entry.attempt.at))}",
        strong = true,
    )
    FieldText("操作尾号 ${entry.attempt.opId.takeLast(8)} · ${entry.description()}", warning = entry.attempt.step != VerificationStep.APPLIED)
    if (entry.action == URGENT) FieldText("未确认通知送达，请同时电话通知。", warning = true)
    if (entry.pending && model.ticket.epoch == null) {
        FieldButton("核对原号并继续", enabled = now.toEpochMilli() >= entry.attempt.retryAt) { model.recover(entry) }
    }
}

@Composable
private fun AnomalyHome(
    page: AnomalyPage.Home,
    model: AnomalyViewModel,
    now: Instant,
) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            if (page.offline) FieldText("仅本机资料，无法确认实时状态。不能办理处置或发送采集稿。", warning = true)
            if (model.report) {
                FieldButton(if (page.offline) "紧急采集 · 须电话通知" else "紧急上报", main = true) { model.begin(true, page.offline) }
                FieldButton(if (page.offline) "手工采集" else "手工上报") { model.begin(false, page.offline) }
            }
            FieldButton("刷新异常与回执") { model.home(page.filter) }
        }
        items(page.entries.filter { it.pending }) { Operation(it, model, now) }
        if (page.hints.isNotEmpty()) {
            item { FieldText("任务下发时的未关闭异常 · ${siteTime.format(model.ticket.pulledAt)}", strong = true) }
            items(page.hints) { hint ->
                if (page.offline) FieldText(hint.label, warning = true) else FieldButton(hint.label) { model.open(hint.id) }
            }
        }
        val list = page.list
        if (list != null) {
            item {
                HorizontalDivider()
                FieldText("异常台账 · ${states[page.filter.orEmpty()] ?: "全部"} · ${list.total} 条", strong = true)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FieldButton("全部", Modifier.weight(1f)) { model.home() }
                    FieldButton("待处置", Modifier.weight(1f)) { model.home("PENDING") }
                    FieldButton("观察中", Modifier.weight(1f)) { model.home("OBSERVING") }
                }
            }
            items(list.items.orEmpty()) { row ->
                HorizontalDivider()
                Summary(row)
                row.id?.let { id -> FieldButton("查看来源与处置") { model.open(id) } }
            }
            item {
                val number = checkNotNull(list.page)
                FieldText("第 $number 页")
                if (number > 1) FieldButton("上一页") { model.home(page.filter, number.toInt() - 1) }
                if (number * checkNotNull(list.propertySize) < checkNotNull(list.total)) {
                    FieldButton("下一页") { model.home(page.filter, number.toInt() + 1) }
                }
            }
        }
        if (page.drafts.isNotEmpty()) item { FieldText("本机采集稿 · 未上报、未通知", strong = true, warning = true) }
        items(page.drafts) { draft ->
            HorizontalDivider()
            FieldText("${siteTime.format(Instant.parse(draft.collected))} · ${grade(draft.level)} · ${draft.code}")
            FieldText(draft.description)
            draft.photos.forEachIndexed { index, photo -> FieldButton("本机照片 ${index + 1}") { model.preview(photo) } }
        }
        if (page.entries.any { !it.pending }) item { FieldText("本机历史回执", strong = true) }
        items(page.entries.filterNot { it.pending }) { Operation(it, model, now) }
    }
}

@Composable
private fun Summary(row: AnomalySummary) {
    FieldText("${row.docNo} · ${grade(row.level?.value)} · ${states[row.status.orEmpty()] ?: "待核对"}", strong = true)
    FieldText(listOfNotNull(row.targetLabel, row.itemName, row.pointCode, row.phenomenonCode).joinToString(" · "))
    row.description?.let { FieldText(it) }
    FieldText("共 ${row.occurrenceCount} 次 · 最近发现 ${moment(row.lastFoundAt)}")
    row.latestValue?.let { FieldText("最近读数 $it") }
    row.observeUntil?.let { FieldText("观察至 ${moment(it)}") }
    if (row.recheckDue == true) FieldText("观察已到期，请复查", warning = true)
    if (row.dualBranch == true) FieldText("抢修和隐患分别跟进，单线反馈不销除原异常。", warning = true)
}

private fun branchText(row: AnomalyBranch): String {
    val kind =
        when (row.request) {
            "EMERGENCY" -> "事故抢修"
            "DRAFT" -> "报修草稿"
            "TO_REPAIR" -> "转报修"
            "URGENT" -> "紧急隐患"
            else -> if (row.targetType == "WO") "维修" else "隐患"
        }
    if (row.stage == "SOURCE_DRAFT") return "$kind · 已留来源草稿，请设备员在管理端核对"
    if (row.stage == "SUPERSEDED") return "$kind · 原请求已结束"
    if (row.targetId == null || row.stage == "PENDING_CONNECTION") return "$kind · 待接，尚无单据回执"
    val status =
        when (row.stage) {
            "WO_DRAFT" -> "草稿待确认，尚未提交"
            "LINKED" -> "已关联"
            "CLOSED" -> if (row.targetType == "WO") "工单已关闭" else "隐患已销号"
            "REJECTED" -> "已驳回"
            "VOIDED" -> "已作废"
            "CANCELLED" -> "已撤销"
            "RECTIFIED" -> "已整改，待销号"
            "IN_PROGRESS" -> "执行中"
            "PENDING_ACCEPTANCE" -> "待验收"
            "DRAFT" -> if (row.targetType == "HAZARD") "初报已存，待补证或分派核实人" else "已退回草稿"
            "PENDING_VERIFY" -> "待核实"
            "PENDING_RECTIFY" -> "待整改"
            "PENDING_MAJOR_CONFIRM" -> "待重大确认"
            "DUPLICATE" -> "核实为重复上报"
            "NOT_HAZARD" -> "核实为非隐患"
            else -> workStates[row.stage] ?: "进度待核对"
        }
    return listOfNotNull(kind, row.targetNo, status).joinToString(" · ")
}

@Composable
private fun AnomalyDetails(
    page: AnomalyPage.Detail,
    model: AnomalyViewModel,
    work: (UUID) -> Unit,
) {
    val detail = page.data
    val row = checkNotNull(detail.anomaly)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Summary(row)
            row.handleDeadline?.let { FieldText("处置期限 ${moment(it)}") }
            if (row.escalated == true) FieldText("已记录超时升级，通知送达待确认", warning = true)
            detail.branches.orEmpty().forEach { branch ->
                FieldText(branchText(branch))
                if (branch.targetType == "WO" && WORK_VIEW in model.ticket.repairRights) {
                    branch.targetId?.let { id -> FieldButton("查回原工单") { work(id) } }
                }
            }
            FieldButton("刷新原异常") { model.open(checkNotNull(row.id)) }
            if (model.handle) {
                detail.availableActions.orEmpty().filter { it in mobileHandling }.forEach { action ->
                    FieldButton(actionText.getValue(action), main = true) { model.act(page, action) }
                }
            }
            FieldText("每次发现", strong = true)
        }
        items(detail.occurrences.orEmpty()) { at ->
            HorizontalDivider()
            val source =
                when (at.source) {
                    "MANUAL" -> "手工上报"
                    "TREND" -> "趋势预警"
                    "URGENT_BUTTON" -> "紧急上报"
                    "CARE" -> "特护"
                    else -> "巡检发现"
                }
            FieldText("$source · ${grade(at.level?.value)} · ${moment(at.foundAt)}", strong = true)
            FieldText("接收 ${moment(at.receivedAt)}")
            if (at.timeSuspect == true) FieldText("终端时间存疑", warning = true)
            at.recordId?.let { FieldText("检查记录尾号 ${it.toString().takeLast(8)}") }
            at.originalLevel?.let { FieldText("检查原判 ${grade(it.value)}") }
            at.value?.let { FieldText("读数 $it ${at.unitCode.orEmpty()}") }
            at.trend?.let {
                FieldText(if (it.reason == "RATE") "变化率超过 ${it.ratePct}%" else "连续上升 ${it.riseCount} 次")
            }
            at.phenomenonCode?.let { FieldText("现象 $it") }
            at.description?.let { FieldText(it) }
            if (at.photoMissing == true) FieldText("缺少策略要求的照片", warning = true)
            at.photoIds.orEmpty().forEachIndexed { index, file -> FieldButton("发现照片 ${index + 1}") { model.thumbnail(page, file) } }
        }
        item { FieldText("处置历史", strong = true) }
        items(detail.history.orEmpty()) { entry ->
            HorizontalDivider()
            FieldText(
                "${moment(
                    entry.actedAt,
                )} · ${actionText[entry.action.orEmpty()] ?: "状态反馈"} · ${states[entry.toStatus.orEmpty()].orEmpty()}",
            )
            entry.comment?.let { FieldText(it) }
            entry.observeUntil?.let { FieldText("观察至 ${moment(it)}") }
            if (entry.timeSuspect == true) FieldText("终端时间存疑，接收于 ${moment(entry.receivedAt)}", warning = true)
            entry.photoIds.orEmpty().forEachIndexed { index, file -> FieldButton("处置照片 ${index + 1}") { model.thumbnail(page, file) } }
        }
    }
}

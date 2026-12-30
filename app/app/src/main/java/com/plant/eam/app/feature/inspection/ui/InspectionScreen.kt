@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.feature.inspection.ui

import android.app.Activity
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.plant.eam.app.EamApplication
import com.plant.eam.app.device.FieldPhotoCapture
import com.plant.eam.app.device.NfcForegroundReader
import com.plant.eam.app.feature.inspection.data.BIND
import com.plant.eam.app.feature.inspection.data.CHECK_IN
import com.plant.eam.app.feature.inspection.data.DAMAGE
import com.plant.eam.app.feature.inspection.data.FINISH
import com.plant.eam.app.feature.inspection.data.FieldCapture
import com.plant.eam.app.feature.inspection.data.InspectionEntry
import com.plant.eam.app.feature.inspection.data.InspectionTicket
import com.plant.eam.app.feature.inspection.data.RouteSheet
import com.plant.eam.app.feature.inspection.data.START
import com.plant.eam.app.feature.inspection.data.SUBMIT
import com.plant.eam.app.feature.inspection.data.description
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.feature.verify.ui.VerificationButton
import com.plant.eam.app.generated.model.CheckpointView
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val date = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"))
private val danger = Color(0xFFB3261E)

@Composable
internal fun FieldButton(
    label: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    main: Boolean = false,
    enabled: Boolean = true,
    click: () -> Unit,
) = VerificationButton(label, modifier.widthIn(min = 56.dp), main, enabled, click)

@Composable
internal fun FieldText(
    value: String,
    strong: Boolean = false,
    warning: Boolean = false,
) {
    Text(
        value,
        color = if (warning) danger else Color(0xFF1C1D1A),
        fontSize = if (strong) 18.sp else 16.sp,
        fontWeight = if (strong) FontWeight.Bold else FontWeight.Normal,
    )
}

@Composable
internal fun InspectionScreen(
    app: EamApplication,
    ticket: InspectionTicket,
    admin: Boolean,
    exit: () -> Unit,
) {
    val activity = LocalContext.current as Activity
    val lifecycle = (activity as LifecycleOwner).lifecycle
    val scope = rememberCoroutineScope()
    val model = remember { InspectionViewModel(app, ticket, admin, scope) }
    var foreground by remember { mutableStateOf(lifecycle.currentState == Lifecycle.State.RESUMED) }
    var now by remember { mutableStateOf(model.clockTime()) }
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
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        model.resume()
                        foreground = true
                    }

                    Lifecycle.Event.ON_PAUSE -> {
                        foreground = false
                        model.pause()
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
                model.start()
            }
            now = model.clockTime()
            remaining = app.sessionRemainingMillis()
            delay(1000)
        }
        leave()
    }
    if (!foreground || !model.active()) return
    Surface(Modifier.fillMaxSize(), color = Color(0xFFF8F7F3), contentColor = Color(0xFF1C1D1A)) {
        Box(Modifier.safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val view = model.page
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FieldButton("返回", Modifier) { model.back(::leave) }
                    Column(Modifier.weight(1f)) {
                        FieldText(if (admin) "巡检点 NFC 管理" else "本班巡检与点检", strong = true)
                        val idle = remaining
                        if (idle != null && ticket.registration.mode == TerminalMode.SHARED) {
                            FieldText("共用终端 · 剩余 ${idle.coerceAtLeast(0) / 1000} 秒")
                        }
                    }
                    if ((view is FieldPage.Home || view is FieldPage.Notice) && ticket.epoch == null) {
                        FieldButton("同步", Modifier) {
                            leave()
                            app.scheduleImmediateSync()
                        }
                    }
                }
                HorizontalDivider()
                key(view) {
                    when (view) {
                        FieldPage.Busy -> {
                            FieldText("正在核对本人、本机资料和操作进度…")
                        }

                        is FieldPage.Notice -> {
                            FieldText(view.text, warning = true)
                            FieldButton("重新读取本人资料") { model.start() }
                        }

                        is FieldPage.Home -> {
                            Tasks(view, model, now)
                        }

                        is FieldPage.Admin -> {
                            Tags(view, model)
                        }

                        is FieldPage.Route -> {
                            Stops(view, model, now)
                        }

                        is FieldPage.Editor -> {
                            Window(view.route.sheet, now)
                            PointEditor(view, model)
                        }

                        is FieldPage.Camera -> {
                            var failed by remember { mutableStateOf(false) }
                            if (failed) {
                                FieldText("相机或水印不可用，请返回重拍", warning = true)
                            } else {
                                CameraPermissionGate {
                                    FieldPhotoCapture(
                                        app.clock,
                                        view.place,
                                        model.person,
                                        view.editor.route.sheet.id,
                                        "巡检任务",
                                        { at, jpeg -> model.captured(view, at, jpeg) },
                                        { failed = true },
                                    )
                                }
                            }
                        }

                        is FieldPage.Preview -> {
                            val bitmap = remember(view) { BitmapFactory.decodeByteArray(view.jpeg, 0, view.jpeg.size) }
                            if (bitmap == null) {
                                FieldText("照片无法读取", warning = true)
                            } else {
                                Image(bitmap.asImageBitmap(), "现场水印照片", Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Window(
    sheet: RouteSheet,
    now: Instant,
) {
    val status =
        when (sheet.status) {
            "PENDING" -> "○ 待开始"
            "IN_PROGRESS" -> "◐ 执行中"
            "COMPLETED" -> "■ 已交单"
            "COMPLETED_LATE" -> "■ 超时完成"
            "MISSED" -> "△ 原判漏检"
            "CANCELLED" -> "已撤回"
            else -> "待核对"
        }
    val duration = Duration.between(now, sheet.end)
    val countdown =
        when {
            now < sheet.start -> "距开窗 ${Duration.between(now, sheet.start).toMinutes()} 分"
            duration.isNegative -> "已过窗 ${duration.abs().toMinutes()} 分"
            else -> "剩 ${duration.toMinutes()} 分 ${duration.seconds % 60} 秒"
        }
    FieldText("${date.format(sheet.start)} 至 ${date.format(sheet.end)} · $countdown")
    val progress = if (sheet.stops.isEmpty()) "仅摘要" else "已交 ${sheet.stops.count { it.submitted }}/${sheet.stops.size} 点"
    FieldText("$status · $progress", warning = sheet.status in setOf("COMPLETED_LATE", "MISSED"))
}

@Composable
private fun Receipt(
    entry: InspectionEntry,
    model: InspectionViewModel,
    now: Instant,
) {
    val name =
        when (entry.action) {
            START -> "开始"
            CHECK_IN -> "打卡"
            DAMAGE -> "标签异常"
            SUBMIT -> "整点提交"
            FINISH -> "交单"
            else -> "绑定"
        }
    val point = if (entry.stop > 0) "第 ${entry.stop} 点 · " else ""
    val warning = entry.pending || entry.attempt.step == VerificationStep.REJECTED || entry.notice.contains("存疑")
    FieldText("$point$name · ${date.format(Instant.parse(entry.attempt.at))} · ${entry.description()}", warning = warning)
    if (entry.pending && model.connected) {
        val wait = entry.attempt.retryAt - now.toEpochMilli()
        val action = if (entry.attempt.step in setOf(VerificationStep.PARTS, VerificationStep.COMPLETE)) "继续原照片上传" else "核对原操作"
        FieldButton(if (wait > 0) "${wait / 1000 + 1} 秒后可重试" else action, enabled = wait <= 0) { model.recover(entry) }
    }
}

@Composable
private fun Tasks(
    view: FieldPage.Home,
    model: InspectionViewModel,
    now: Instant,
) {
    val online = model.connected
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            if (!online && model.ticket.epoch == null) {
                FieldText("未能联网核对身份，仅可存本机采集稿", warning = true)
                FieldButton("恢复联网核对") { model.start() }
            }
            FieldText("本人所在作业组或岗位 · ${date.format(model.ticket.pulledAt)} 下发", strong = true)
            FieldText("仅显示授权窗口。改派、撤回、转移或滑出窗口后移除，未决操作保留。")
            FieldText("本机采集稿待核对，不会自动补传。")
            view.message?.let { FieldText(it, warning = true) }
            if (view.sheets.isEmpty()) FieldText("当前没有下发的任务")
        }
        items(view.sheets, key = { it.id }) { sheet ->
            HorizontalDivider()
            FieldText(sheet.title, strong = true)
            FieldText("${sheet.source} · 任务尾号 ${sheet.id.takeLast(8)}")
            Window(sheet, now)
            model.openHints(sheet).forEach { FieldText(it, warning = true) }
            val last = view.entries.firstOrNull { it.entity == sheet.id }
            if (last != null) Receipt(last, model, now)
            if (view.entries.any { it.entity == sheet.id && it !== last && it.notice.contains("时间存疑") }) {
                FieldText("曾有终端时间存疑，须核对原执行组记录", warning = true)
            }
            val drafts = view.drafts.filter { it.task == sheet.id }
            if (drafts.isNotEmpty()) FieldText("待核对采集稿 ${drafts.size} 份 · 仅本机")
            if (sheet.stops.isNotEmpty()) {
                if (online && last?.pending != true) {
                    val begin = START in sheet.actions
                    FieldButton(if (begin) "开始本班任务" else "在线核对路线", main = true) { model.open(sheet.id, false, begin) }
                }
                FieldButton("本机采集与草稿", main = !online) { model.open(sheet.id, true) }
            }
        }
        val waiting = view.entries.filter { e -> e.pending && view.sheets.none { it.id == e.entity } }
        if (waiting.isNotEmpty() && online) {
            item { FieldText("原任务已不在窗口内，仅可核对原号", warning = true) }
            items(waiting) { entry ->
                FieldButton("核对原号 · ${entry.attempt.opId.takeLast(8)}", enabled = entry.attempt.retryAt <= now.toEpochMilli()) {
                    model.recover(entry)
                }
            }
        }
    }
}

@Composable
internal fun ReadTag(onUid: (String) -> Unit) {
    val activity = LocalContext.current as Activity
    var available by remember { mutableStateOf(true) }
    DisposableEffect(activity) {
        val reader = NfcForegroundReader(activity)
        val lifecycle = (activity as LifecycleOwner).lifecycle
        var listening = true
        lifecycle.addObserver(reader)
        available =
            runCatching {
                reader.start {
                    if (listening && lifecycle.currentState == Lifecycle.State.RESUMED) onUid(it)
                }
            }.getOrDefault(false)
        onDispose {
            listening = false
            lifecycle.removeObserver(reader)
            runCatching { reader.stop() }
            Unit
        }
    }
    FieldText(if (available) "请贴近巡检点 NFC 标签" else "未检测到可用 NFC，请检查终端", strong = true, warning = !available)
}

@Composable
private fun Stops(
    view: FieldPage.Route,
    model: InspectionViewModel,
    now: Instant,
) {
    val sheet = view.sheet
    val pending = view.last?.pending == true
    val local = view.local
    val missing = sheet.stops.filterNot { it.submitted }
    var confirm by remember { mutableStateOf(false) }
    FieldText(sheet.title, strong = true)
    Window(sheet, now)
    if (local) {
        FieldText("下载原件 · 仅采集，不能打卡、启停或交单", warning = true)
    } else {
        FieldText("在线核对 · ${sheet.source}")
    }
    if (!confirm && !pending && missing.any { if (local) it.tag != null else CHECK_IN in it.actions }) {
        ReadTag { model.readTag(view, it) }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            view.message?.takeIf { it != view.last?.description() }?.let { FieldText(it, warning = true) }
            if (!local) view.last?.let { Receipt(it, model, now) }
            if (!local && !pending && START in sheet.actions) FieldButton("开始任务", main = true) { model.task(view, START) }
        }
        items(sheet.stops, key = { it.seq }) { stop ->
            HorizontalDivider()
            FieldText("第 ${stop.seq} 点 · ${stop.name}", strong = true)
            val saved = view.drafts.firstOrNull { it.matches(sheet, stop) }
            val prior = view.drafts.any { it.seq == stop.seq }
            when {
                stop.submitted -> {
                    FieldText("■ 本点已交")
                }

                pending -> {
                    FieldText("原号未决，请先核对")
                }

                local && stop.machines.isEmpty() -> {
                    FieldText("当前无可采集资料")
                }

                local -> {
                    if (saved != null) FieldText("采集于 ${date.format(Instant.parse(saved.collected))} · 待核对")
                    if (saved == null && prior) FieldText("原版本或实物已变化，旧稿已隔离")
                    if (saved != null && stop.canCollect(sheet.nfc, saved.input)) {
                        FieldButton("继续本机采集稿") { model.edit(view, stop, input = saved.input) }
                    }
                    if (stop.canCollect(sheet.nfc, FieldCapture())) {
                        FieldButton("本机采集") { model.edit(view, stop) }
                    } else if (stop.tag != null) {
                        FieldButton("标签异常 · 本机留据") { model.edit(view, stop, damage = true) }
                    } else {
                        FieldText("无本人打卡依据，不能填写")
                    }
                }

                SUBMIT in stop.actions -> {
                    FieldButton("填写 ${stop.machines.size} 台设备", main = true) { model.edit(view, stop) }
                }

                DAMAGE in stop.actions -> {
                    FieldButton("标签异常 · 拍照说明") { model.edit(view, stop, damage = true) }
                }

                else -> {
                    FieldText("当前没有本人本机可办动作")
                }
            }
        }
        if (!local && !pending && FINISH in sheet.actions) {
            item {
                if (confirm) {
                    val todo = missing.joinToString("、") { it.name }
                    FieldText(if (missing.isEmpty()) "所有点已交，请确认交单" else "以下点未交，将保留缺项记录 · $todo", warning = missing.isNotEmpty())
                    FieldButton("确认交单", main = true) { model.task(view, FINISH) }
                    FieldButton("返回逐点核对") { confirm = false }
                } else {
                    FieldButton("核对并交单 · 未交 ${missing.size} 点", main = true) { confirm = true }
                }
            }
        }
    }
}

@Composable
private fun Tags(
    view: FieldPage.Admin,
    model: InspectionViewModel,
) {
    val result = view.list
    var query by remember { mutableStateOf(result.query) }
    var selected by remember { mutableStateOf<CheckpointView?>(null) }
    val point = selected
    if (point != null && model.tagReady) {
        FieldText("${point.code} · ${point.name}", strong = true)
        FieldText("${point.locationName} · 版本 ${point.version}")
        FieldText("已读到标签，请确认点位。${if (point.bound == true) "将替换原绑定。" else ""}")
        FieldButton("在线确认绑定", main = true) { model.bind(view, point, null) }
        FieldButton("取消") {
            model.clearTag()
            selected = null
        }
        return
    }
    if (model.tagReady) {
        FieldText("标签已读取 · 请选择本次绑定点", strong = true)
        FieldButton("重新读取标签") { model.clearTag() }
    } else {
        ReadTag {
            selected = null
            model.readBinding(view, it)
        }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            view.message?.let { FieldText(it, strong = true) }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                singleLine = true,
                label = { Text("点位名称或编码") },
            )
            FieldButton("查询可管理的打卡点") { model.checkpoints(query, 1) }
            if (result.points.isEmpty()) FieldText("此范围内没有可管理的点位")
        }
        items(result.points) { item ->
            HorizontalDivider()
            FieldText("${item.code} · ${item.name}", strong = true)
            FieldText("${item.locationName} · ${if (item.bound == true) "已绑定" else "未绑定"}")
            val pending = result.pending.singleOrNull { it.entity == item.id.toString() }
            if (BIND in item.availableActions.orEmpty()) {
                if (pending != null) {
                    FieldButton("核对原绑定回执") { model.bind(view, item, pending) }
                } else {
                    FieldButton("选择绑定点", enabled = model.tagReady) { selected = item }
                }
            }
        }
        item {
            if (result.page > 1) FieldButton("上一页") { model.checkpoints(result.query, result.page - 1) }
            if (result.more) FieldButton("下一页") { model.checkpoints(result.query, result.page + 1) }
        }
    }
}

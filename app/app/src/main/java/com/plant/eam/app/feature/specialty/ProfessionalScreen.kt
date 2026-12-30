package com.plant.eam.app.feature.specialty

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.plant.eam.app.EamApplication
import com.plant.eam.app.device.CameraQrScanner
import com.plant.eam.app.generated.model.SpecInput
import com.plant.eam.app.generated.model.SpecJob
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private val titles =
    mapOf(
        "ELEC" to "电气预试",
        "LIGHTNING" to "防雷检测",
        "UPS" to "放电试验",
        "INTERLOCK" to "联锁试验",
        "TML" to "测厚",
        "LDAR" to "泄漏检测",
        "RAD" to "辐射监测",
        "WELD" to "焊口",
        "NDT" to "无损检测",
        "record" to "记录检测",
        "recheck" to "复验",
        "weld" to "记录焊接",
        "repair" to "修复",
        "battery" to "电池更换",
        "heat" to "热处理",
        "PASS" to "合格",
        "FAIL" to "不合格",
        "WARN" to "预警",
        "ALARM" to "报警",
    )

@Composable
internal fun professionalScreen(
    app: EamApplication,
    registration: TerminalRegistration,
    session: ActiveMobileSession?,
    user: UUID,
    exit: () -> Unit,
) {
    val store = remember { ProfessionalStore(app, registration, session, user) }
    val coroutine = rememberCoroutineScope()
    val context = LocalContext.current
    var jobs by remember { mutableStateOf<List<SpecJob>>(emptyList()) }
    var receipts by remember { mutableStateOf<List<ProfessionalStore.Recorded>>(emptyList()) }
    var pending by remember { mutableStateOf<List<UUID>>(emptyList()) }
    var rejected by remember { mutableStateOf<List<String>>(emptyList()) }
    var current by remember { mutableStateOf<SpecJob?>(null) }
    var filter by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val activity = context as Activity
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val prior = activity.window.attributes.flags and flag != 0
        activity.window.addFlags(flag)
        val lifecycle = (context as LifecycleOwner).lifecycle
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) exit() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (!prior) activity.window.clearFlags(flag)
        }
    }

    fun refresh(operation: suspend () -> String = { "" }) {
        if (busy) return
        busy = true
        coroutine.launch {
            message = ""
            try {
                message = withContext(Dispatchers.IO) { operation() }
                jobs = withContext(Dispatchers.IO) { store.tasks().tasks.orEmpty() }
            } catch (e: Exception) {
                jobs = emptyList()
                message += " 请核对回执和待传记录，联网后刷新任务。"
            } finally {
                try {
                    withContext(Dispatchers.IO) {
                        Triple(store.pending(), store.receipts(), store.rejected())
                    }.also {
                        pending = it.first
                        receipts = it.second
                        rejected = it.third
                    }
                } catch (e: Exception) {
                    exit()
                }
                busy = false
                current = null
            }
        }
    }
    LaunchedEffect(Unit) { refresh() }
    BackHandler {
        if (scanning) {
            scanning = false
        } else if (current != null) {
            current = null
        } else {
            exit()
        }
    }
    if (scanning) {
        CameraPermissionGate {
            CameraQrScanner(
                onPayload = { text ->
                    val target = scannedEquipment(text) ?: text.trim().takeIf { raw -> jobs.any { it.code == raw } }
                    if (target != null) {
                        filter = target
                        message = ""
                    } else {
                        message = "请扫描设备或当前任务点位码"
                    }
                    scanning = false
                },
                onError = {
                    scanning = false
                    message = "未读到对象编号"
                },
            )
        }
        return
    }
    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TextButton(onClick = { if (current != null) current = null else exit() }) { Text("返回") }
        complianceRecords(store, session != null)
        Text("专业检测与焊接", style = MaterialTheme.typography.titleLarge)
        if (session == null) Text("离线记录仅保存在本机，联网后需本人续传。")
        if (message.isNotBlank()) Text(message)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val selected = current
        if (selected == null) {
            Button(onClick = { refresh() }, enabled = !busy) { Text("刷新任务与回执") }
            pending.forEach { id ->
                Text("待传任务 $id")
                if (session != null) {
                    Button(onClick = {
                        refresh { "原号已确认 · 第 " + store.send(id).version + " 版" }
                    }, enabled = !busy) { Text("按原号续传") }
                }
            }
            rejected.forEach { Text("需复核的原操作号 $it") }
            OutlinedTextField(value = filter, onValueChange = { filter = it }, label = { Text("点位、焊口或设备编号") })
            TextButton(onClick = { scanning = true }, enabled = !busy) { Text("扫码选点") }
            jobs.filter { filter.isBlank() || it.code == filter || it.equipment == filter }.forEach { job ->
                HorizontalDivider()
                Text(titles[job.kind] + " · " + job.code + " · " + job.part)
                Text("设备 " + job.equipment + "　" + (job.due?.toString() ?: "按委托办理"))
                Button(onClick = { current = job }, enabled = !busy && job.id !in pending) { Text("查看与填写") }
            }
            if (jobs.isEmpty() && !busy) Text("当前无可办理任务")
            Text("历次回执", style = MaterialTheme.typography.titleMedium)
            receipts.forEach {
                val proof = it.receipt
                val input = it.input
                HorizontalDivider()
                Text(input.code + " · " + titles[it.action] + " · 第 " + proof.version + " 版")
                Text("采集 " + input.observed + " · 受理 " + proof.recorded)
                Text((titles[proof.result] ?: proof.result.orEmpty()) + " · " + proof.status.orEmpty())
                input.value?.let { reading -> Text(reading.toPlainString() + " " + input.unit.orEmpty()) }
                input.readings?.let { list -> Text(list.joinToString(" / ") { n -> n.toPlainString() }) }
                input.checks?.let { list -> Text(list.joinToString(" / ") { ok -> if (ok) "合格" else "不合格" }) }
                Text(input.note.orEmpty())
                Text("任务 " + proof.id + " · 操作 " + proof.operation)
            }
        } else {
            key(selected.id, selected.version) {
                readingForm(selected, busy) { action, input ->
                    refresh {
                        store.save(selected, action, input)
                        if (session == null) {
                            "已保存在本机，等待续传"
                        } else {
                            "已回读第 " + store.send(requireNotNull(selected.id)).version + " 版"
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun readingForm(
    job: SpecJob,
    busy: Boolean,
    save: (String, SpecInput) -> Unit,
) {
    var chosen by remember { mutableStateOf(job.availableActions.orEmpty().firstOrNull()) }
    Text(job.code + " · " + job.part + " · " + job.equipment)
    if (job.kind == "TML" || job.kind == "LDAR") {
        val previous = job.previous
        Text(
            if (previous == null) {
                "暂无可比的上次读数"
            } else {
                "上次 " + job.previousDate + " · " + previous.toPlainString() + " " + job.unit.orEmpty()
            },
        )
        if (job.kind == "LDAR") {
            job.threshold?.let { Text("本轮判定限 " + it.toPlainString() + " " + job.unit.orEmpty()) }
            job.firstDue?.let { Text("首次修复期限 $it") }
            job.finalDue?.let { Text("最终修复期限 $it") }
        }
    }
    job.availableActions.orEmpty().forEach { name ->
        OutlinedButton(onClick = { chosen = name }, enabled = !busy && name != chosen) { Text(titles[name] ?: name) }
    }
    val action = chosen ?: return
    key(action) {
        Text(titles[action] ?: action, style = MaterialTheme.typography.titleMedium)
        val values = remember { mutableStateMapOf<String, String>() }
        val checks = remember { mutableStateMapOf<Int, Boolean>() }
        val measuring = action == "record" || action == "recheck"
        val meter = measuring && job.kind != "INTERLOCK"
        val weld = job.kind == "WELD" && (action == "weld" || action == "repair")
        val numeric = measuring && job.kind in setOf("TML", "LDAR", "RAD")
        val report = measuring && job.kind == "LIGHTNING"
        val radiation = measuring && job.kind == "RAD"

        fun id(name: String) = values[name]?.let { runCatching { UUID.fromString(it) }.getOrNull() }

        @Composable
        fun field(
            name: String,
            title: String,
        ) {
            OutlinedTextField(
                value = values[name].orEmpty(),
                onValueChange = { values[name] = it },
                label = { Text(title) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (meter) field("meter", "检定项目 ID")
        if (weld) field("welder", "焊工人员 ID · 按焊接日复核资格")
        if (measuring) {
            job.standards.orEmpty().forEachIndexed { i, item ->
                field("r$i", item.item + "（" + item.unit + "）")
            }
            job.checklist.orEmpty().forEachIndexed { i, item ->
                Text(item)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(true, false).forEach { passed ->
                        OutlinedButton(onClick = { checks[i] = passed }, enabled = !busy && checks[i] != passed) {
                            Text(if (passed) "合格" else "不合格")
                        }
                    }
                }
            }
        }
        if (numeric) field("value", if (radiation) "剂量率" else "实测值 · " + job.unit)
        if (measuring && job.kind == "TML") {
            Text("区段 " + job.segment + " · " + job.method)
            field("swell", "焦炭塔鼓胀变形（适用时填写）")
            field("point", "焦炭塔变形测点")
        }
        if (radiation) {
            field("unit", "剂量率单位")
            field("point", "辐射监测点")
            listOf("PASS", "FAIL").forEach { result ->
                OutlinedButton(onClick = { values["result"] = result }, enabled = !busy && values["result"] != result) {
                    Text(requireNotNull(titles[result]))
                }
            }
        }
        if (report) {
            field("report", "检测报告编号")
            field("file", "已上传的受控报告 ID")
        }
        if (action == "battery") field("point", "电池编号")
        field("note", "现场记录、异常或修复情况")
        val readings =
            job.standards
                .orEmpty()
                .indices
                .mapNotNull { values["r$it"]?.toBigDecimalOrNull() }
        val complete =
            !values["note"].isNullOrBlank() && (!meter || id("meter") != null) &&
                (!weld || id("welder") != null) && (!numeric || values["value"]?.toBigDecimalOrNull() != null) &&
                (!report || (id("file") != null && !values["report"].isNullOrBlank())) &&
                (!radiation || (!values["unit"].isNullOrBlank() && !values["point"].isNullOrBlank() && values["result"] != null)) &&
                (action != "battery" || !values["point"].isNullOrBlank()) &&
                (!measuring || (readings.size == job.standards.orEmpty().size && checks.size == job.checklist.orEmpty().size))
        if (!complete) Text("请补齐记录、逐项读数及适用凭据")
        Button(
            enabled = complete && !busy,
            onClick = {
                save(
                    action,
                    SpecInput(
                        instrument = id("meter"),
                        person = id("welder"),
                        note = values["note"],
                        method = job.method,
                        segment = job.segment,
                        unit = if (radiation) values["unit"] else job.unit,
                        value = values["value"]?.toBigDecimalOrNull(),
                        swell = values["swell"]?.toBigDecimalOrNull(),
                        point = values["point"],
                        report = values["report"],
                        attachment = id("file"),
                        conclusion = values["result"],
                        readings = readings.takeIf { it.isNotEmpty() },
                        checks =
                            checks
                                .toSortedMap()
                                .values
                                .toList()
                                .takeIf { it.isNotEmpty() },
                    ),
                )
            },
        ) { Text("保存现场记录") }
    }
}

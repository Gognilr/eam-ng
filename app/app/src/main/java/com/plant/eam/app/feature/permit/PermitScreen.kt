package com.plant.eam.app.feature.permit

import android.app.Activity
import android.graphics.BitmapFactory
import android.util.Base64
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.plant.eam.app.EamApplication
import com.plant.eam.app.device.CameraQrScanner
import com.plant.eam.app.feature.project.signatureInk
import com.plant.eam.app.generated.model.EnergyAction
import com.plant.eam.app.generated.model.EnergyCommand
import com.plant.eam.app.generated.model.EnergyView
import com.plant.eam.app.generated.model.PermitChoice
import com.plant.eam.app.generated.model.PermitCommand
import com.plant.eam.app.generated.model.PermitDeskView
import com.plant.eam.app.generated.model.PermitInput
import com.plant.eam.app.generated.model.PermitPerson
import com.plant.eam.app.generated.model.PermitSample
import com.plant.eam.app.generated.model.PermitScan
import com.plant.eam.app.generated.model.PermitView
import com.plant.eam.app.generated.model.ProjectIdentity
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

private val titles =
    mapOf(
        "HOT" to "动火",
        "SPACE" to "受限空间",
        "OPEN" to "管线与设备打开",
        "HEIGHT" to "高处",
        "LIFT" to "吊装",
        "TEMP" to "临时用电",
        "DIG" to "动土",
        "ROAD" to "断路",
        "OTHER" to "非常规检修",
        "INSERT" to "堵盲板",
        "REMOVE" to "抽盲板",
        "NORMAL" to "一般",
        "EXTENDED" to "特殊",
        "SPECIAL" to "特级",
        "L1" to "一级",
        "L2" to "二级",
        "L3" to "三级",
        "L4" to "四级",
        "POWER" to "停送电",
        "WORK" to "电气工作票",
        "SWITCH" to "倒闸操作票",
        "INTERLOCK" to "联锁摘除",
        "VALVE" to "阀门强制",
        "DRAFT" to "待申请",
        "PREPARE" to "准备",
        "SIGNING" to "签批中",
        "ISSUED" to "已签发",
        "ACTIVE" to "当班作业",
        "PAUSED" to "已暂停",
        "UNFINISHED" to "未完交回",
        "RETURNING" to "清场待验",
        "ACCEPTED" to "待关票",
        "CLOSED" to "已办结",
        "EXPIRED" to "超期停工",
        "CANCELLED" to "已取消",
        "RETURNED" to "已退回",
        "BACKUP" to "备用核实中",
        "EXCEPTION" to "异常待核",
        "PROCESSING" to "办理中",
        "IN_FORCE" to "已执行",
        "RESTORING" to "恢复中",
        "INTERRUPTED" to "已中断",
        "INTERNAL" to "综合许可",
        "EXTERNAL" to "外部原票",
        "EXEMPT" to "免办核定",
        "PASS" to "确认",
        "FAIL" to "未通过",
        "LEADER" to "作业负责人",
        "GUARD" to "监护人",
        "WORKER" to "作业人员",
        "TESTER" to "检测人",
        "WELDER" to "动火人",
        "DRIVER" to "起重司机",
        "SIGNAL" to "指挥",
        "ELECTRICIAN" to "电工",
        "CLIMBER" to "登高作业人员",
        "commit" to "施工承诺",
        "owner" to "属地签发",
        "safety" to "安全审批",
        "special" to "特级确认",
        "apply" to "申请",
        "issue" to "签发",
        "handover" to "交接",
        "leader" to "交底",
        "supervisor" to "带班交底",
        "brief" to "本人签认",
        "start" to "开工",
        "resume" to "复工",
        "guard" to "监护",
        "stop" to "叫停",
        "patrol" to "巡查",
        "gas" to "检测",
        "gas-watch" to "核对检测",
        "gas-review" to "复查检测",
        "clear" to "清场",
        "accept" to "验收",
        "close" to "关票",
        "cancel" to "取消",
        "authorize" to "解除授权",
        "release" to "实际解除",
        "review-release" to "解除复核",
        "released" to "解除完毕",
        "measure" to "措施落实",
        "review-measure" to "措施复核",
        "lock" to "上锁挂牌",
        "verify" to "验证",
        "unlock" to "摘锁",
        "personal-lock" to "挂个人锁",
        "request" to "申请",
        "impact" to "生产影响",
        "approve" to "专业批准",
        "disconnect" to "停电",
        "test" to "验电",
        "tag" to "上锁挂牌",
        "confirm" to "申请人核实",
        "restore-request" to "申请恢复",
        "restore-impact" to "复核范围",
        "restore-approve" to "批准恢复",
        "energize" to "送电",
        "receipt" to "结案回执",
        "execute" to "执行",
        "bypass" to "摘除",
        "restore" to "恢复",
        "command" to "发令",
        "watch" to "监护",
        "permit" to "许可",
        "end" to "终结",
        "interrupt" to "中断",
        "extend" to "延期记录",
        "executive" to "负责人批准",
        "process" to "工艺会签",
        "instrument" to "仪表会签",
    )

private fun title(value: String?) = titles[value] ?: value.orEmpty()

private fun time(value: OffsetDateTime?) =
    value
        ?.atZoneSameInstant(ZoneId.of("Asia/Shanghai"))
        ?.format(DateTimeFormatter.ofPattern("MM-dd HH:mm")) ?: "—"

private fun local(value: String): OffsetDateTime =
    java.time.LocalDateTime
        .parse(value, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        .atZone(ZoneId.of("Asia/Shanghai"))
        .toOffsetDateTime()

@Composable
private fun permitEntry(
    label: String,
    value: String,
    change: (String) -> Unit,
) {
    OutlinedTextField(value, change, label = { Text(label) }, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun signingPin(
    value: String,
    change: (String) -> Unit,
) {
    OutlinedTextField(
        value,
        change,
        label = { Text("本人 PIN 二次确认") },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        singleLine = true,
    )
}

@Composable
private fun permitTicket(
    view: PermitView,
    online: Boolean,
) {
    val file = view.file ?: return
    val plan = file.plan ?: return
    Text(file.policy?.heading.orEmpty(), style = MaterialTheme.typography.titleLarge)
    Text(file.number + "　" + title(file.tier) + "　版本 " + file.version)
    Text(plan.task + "　" + file.equipmentName + "　" + file.locationName)
    Text("作业范围 " + plan.scope + "　截止 " + time(file.deadline))
    Text("方案 " + plan.scheme + "　应急 " + plan.emergency + "　告知 " + plan.notice)
    Text("交接班次 " + file.shift + "　监护 " + time(file.guarded) + "　开工 " + time(file.started))
    if (online) {
        Text("服务器状态 " + title(file.status) + "　读取 " + time(view.asOf))
    } else {
        Text("离线缓存 " + time(view.asOf) + "，不能据此作业或签批。", color = MaterialTheme.colorScheme.error)
    }
    for (warning in view.warnings.orEmpty()) Text(warning, color = MaterialTheme.colorScheme.error)
    for (part in file.parts.orEmpty()) {
        HorizontalDivider()
        Text(title(part.type) + "　" + title(part.grade) + "　" + time(part.until))
        for ((k, v) in plan.works
            .orEmpty()
            .firstOrNull { it.type == part.type }
            ?.fields
            .orEmpty()) {
            Text("$k　$v")
        }
        for (measure in part.measures.orEmpty()) {
            val name = part.type + "/" + measure
            Text(measure + if (plan.choices?.get(name) == "YES") " · 适用" else " · 不适用 " + plan.reasons?.get(name))
        }
    }
    for (risk in plan.jha.orEmpty()) Text(listOf(risk.step, risk.hazard, risk.consequence, risk.control).joinToString(" / "))
    if (plan.blind != null) Text("盲板 " + plan.blind + "　位置图 " + plan.drawing)
    for (link in view.links.orEmpty()) Text(title(link.kind) + "　" + link.number + "　" + title(link.state))
    for (v in plan.points.orEmpty()) Text(listOf(v.point, v.method, v.verify, v.circuit).joinToString("　"))
    for (v in plan.machines.orEmpty()) Text("机具 " + v.serial + "　操作人 " + v.operator)
    for (p in file.roster.orEmpty()) {
        val signed =
            file.history.orEmpty().any {
                it.shift == file.shift && it.action == "brief" && it.input?.target == p.person.toString()
            }
        Text(title(p.role) + "　" + p.person + if (signed) "　已签" else "　未签")
    }
    for (v in file.readings.orEmpty()) {
        val item = plan.gases?.getOrNull(v.sample?.index ?: -1)
        Text(
            time(v.sample?.taken) + "　" + item?.item + " " + item?.point + "　" + v.sample?.reading +
                v.sample?.unit + if (v.valid == true) " 合格" else " 无效",
        )
    }
    for (entry in file.history.orEmpty()) {
        Text(time(entry.at) + "　" + title(entry.action) + "　" + entry.input?.target + "　" + title(entry.result))
        Text(
            listOfNotNull(entry.input?.note, entry.input?.lockNo, entry.input?.tagNo, entry.signature).joinToString("　"),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
internal fun permitScreen(
    app: EamApplication,
    registration: TerminalRegistration,
    session: ActiveMobileSession?,
    user: UUID,
    reportHazard: ((String) -> Unit)?,
    exit: () -> Unit,
) {
    val store = remember { PermitStore(app, registration, session, user) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val online = session != null
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var board by remember { mutableStateOf<PermitDeskView?>(null) }
    var ticket by remember { mutableStateOf<PermitView?>(null) }
    var contacts by remember { mutableStateOf<List<EnergyView>?>(null) }
    var energy by remember { mutableStateOf<EnergyView?>(null) }
    var option by remember(ticket) { mutableStateOf<PermitChoice?>(null) }
    var action by remember(energy) { mutableStateOf("") }
    var camera by remember { mutableStateOf("") }
    var badge by remember(option, ticket) { mutableStateOf<ProjectIdentity?>(null) }
    var pass by remember(option, ticket) { mutableStateOf("") }
    var publicView by remember { mutableStateOf(false) }
    var paper by remember(ticket) { mutableStateOf(false) }
    var retry by remember { mutableStateOf<PermitInput?>(null) }
    var uploaded by remember { mutableStateOf<UUID?>(null) }
    val id = ticket?.file?.id
    val opt = option
    val contact = energy?.file
    val doc = ticket
    val selected = opt?.action.orEmpty()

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

    fun task(body: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = ""
        scope.launch {
            try {
                check(store.active())
                body()
                if (!store.active()) exit()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                notice = "未取得有效回执，先暂停作业并核实网络、原件与当班条件。叫停待传记录保留。"
                if (publicView) ticket = null
                if (!store.active()) exit()
            } finally {
                busy = false
            }
        }
    }

    fun refresh() =
        task {
            energy = null
            contacts = null
            ticket = null
            publicView = false
            retry = null
            board = null
            val pending = withContext(Dispatchers.IO) { store.flushStops() }
            board = withContext(Dispatchers.IO) { store.board() }
            if (pending > 0) notice = "仍有 $pending 条叫停未取得回执，立即线下通知属地。"
        }

    fun open(
        target: UUID,
        publicity: Boolean,
    ) = task {
        ticket = null
        publicView = publicity
        retry = null
        ticket = withContext(Dispatchers.IO) { store.detail(target) }
    }

    fun back() {
        when {
            camera.isNotEmpty() -> camera = ""
            opt != null -> option = null
            action.isNotEmpty() -> action = ""
            energy != null -> energy = null
            ticket != null || contacts != null -> refresh()
            else -> exit()
        }
    }
    BackHandler { if (!busy) back() }
    LaunchedEffect(Unit) { refresh() }
    LaunchedEffect(publicView, id) {
        if (id == null || !online) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(15000)
            if (busy || camera.isNotEmpty()) continue
            val previous = ticket ?: return@LaunchedEffect
            try {
                val current = withContext(Dispatchers.IO) { store.detail(id) }
                if (!busy && ticket === previous && (
                        publicView || current.file?.version != previous.file?.version ||
                            current.file?.status != previous.file?.status || current.file?.frozen != previous.file?.frozen ||
                            current.availableActions != previous.availableActions
                    )
                ) {
                    retry = null
                    ticket = current
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!busy && ticket === previous) {
                    ticket = null
                    notice = "无法核实许可，先停工撤离，恢复网络后请刷新。"
                    if (!store.active()) exit()
                }
            }
        }
    }
    if (camera.isNotEmpty()) {
        CameraPermissionGate {
            CameraQrScanner(
                onPayload = { code ->
                    val scan = camera
                    camera = ""
                    if (scan == "ticket") {
                        val key = code.trim().takeIf { it.startsWith("EAM1:PERMIT:") }?.substringAfterLast(':')
                        val parsed = key?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                        if (parsed != null) open(parsed, true) else notice = "请扫描许可公示码"
                    } else {
                        task {
                            val who =
                                if (selected in setOf("brief", "personal-lock", "unlock")) {
                                    UUID.fromString(opt?.target)
                                } else {
                                    doc
                                        ?.file
                                        ?.roster
                                        .orEmpty()
                                        .first { it.role == "LEADER" }
                                        .person
                                }
                            badge = withContext(Dispatchers.IO) { store.inspect(requireNotNull(id), PermitScan(who, code.trim())) }
                            pass = code.trim()
                        }
                    }
                },
                onError = {
                    camera = ""
                    notice = "请重新扫码"
                },
            )
        }
        return
    }
    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row {
            TextButton(onClick = { back() }, enabled = !busy) { Text("返回") }
            TextButton(onClick = { refresh() }, enabled = !busy) { Text("许可清单") }
            if (online) TextButton(enabled = !busy, onClick = { camera = "ticket" }) { Text("扫公示码") }
        }
        if (notice.isNotEmpty()) Text(notice, color = MaterialTheme.colorScheme.error)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (contact != null) {
            Text(title(contact.plan?.kind) + "　" + contact.number)
            Text(title(contact.status) + "　" + contact.plan?.point + "　" + contact.plan?.circuit + "　" + contact.plan?.selector)
            Text("影响 " + contact.plan?.impact + "　恢复期限 " + time(contact.plan?.due))
            Text(contact.plan?.instruction.orEmpty())
            contact.plan?.steps?.forEachIndexed { i, item -> Text((i + 1).toString() + "　" + item) }
            for (e in contact.log.orEmpty()) {
                Text(
                    time(e.time) + "　" + title(e.action) + "　" + title(e.result?.outcome) +
                        "　" + e.result?.note + "　" + e.signature,
                )
            }
            for (a in energy?.availableActions.orEmpty()) Button(enabled = !busy, onClick = { action = a }) { Text(title(a)) }
            if (action.isNotEmpty()) {
                key(contact.id, contact.version, action) {
                    var note by remember { mutableStateOf("") }
                    var pin by remember { mutableStateOf("") }
                    var lock by remember { mutableStateOf("") }
                    var tag by remember { mutableStateOf("") }
                    val op = remember(note, lock, tag) { store.next() }
                    permitEntry("核实范围及实际结果", note) { note = it }
                    if (action == "tag") {
                        permitEntry("锁号", lock) { lock = it }
                        permitEntry("牌号", tag) { tag = it }
                    }
                    signingPin(pin) { pin = it }
                    for (result in listOf("PASS", "FAIL")) {
                        Button(enabled = !busy && pin.isNotEmpty() && note.isNotBlank(), onClick = {
                            val command = EnergyCommand(EnergyAction(op, contact.version, note, result, lock, tag), pin)
                            pin = ""
                            task {
                                val next = withContext(Dispatchers.IO) { store.energy(requireNotNull(contact.id), action, command) }
                                contacts = contacts?.map { if (it.file?.id == contact.id) next else it }
                                energy = next
                                action = ""
                                notice = "专业单据已回读。"
                            }
                        }) { Text(title(action) + " · " + title(result)) }
                    }
                }
            }
        } else if (contacts != null) {
            Text("停送电、联锁及专业单据")
            for (v in contacts.orEmpty()) {
                OutlinedButton(enabled = !busy, onClick = { energy = v }) {
                    Text(title(v.file?.plan?.kind) + " · " + v.file?.plan?.point + " · " + title(v.file?.status))
                }
            }
        } else if (id != null && doc != null) {
            Text(doc.file?.number + "　" + doc.file?.plan?.task)
            Text(if (online) title(doc.file?.status) + "　服务器快照 " + time(doc.asOf) else "离线 · 请先现场暂停，不能据此放行")
            for (warning in doc.warnings.orEmpty()) Text(warning, color = MaterialTheme.colorScheme.error)
            if (doc.availableActions.orEmpty().any { it.action == "stop" }) {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    enabled = !busy,
                    onClick = {
                        task {
                            val input =
                                PermitInput(
                                    operation = store.next(),
                                    version = doc.file?.version,
                                    target = "",
                                    observed = store.now(),
                                    note = "现场险情，立即叫停撤离",
                                    clauses = emptyList(),
                                )
                            withContext(Dispatchers.IO) { store.saveDraft(id, "stop", input) }
                            notice = "现场先停工撤离，叫停已排队，未取得服务端回执。"
                            if (online) {
                                ticket = withContext(Dispatchers.IO) { store.submit(id, "stop", PermitCommand(input = input)) }
                                notice = "已收到服务端叫停回执，核实现场撤离。"
                            }
                        }
                    },
                ) { Text("立即叫停并撤离") }
            }
            if (publicView || paper || opt != null) permitTicket(doc, online)
            if (!publicView) {
                TextButton(onClick = { paper = !paper }) { Text(if (paper) "收起票面" else "展开票面与原件") }
                if (opt == null) {
                    if (online && reportHazard != null) {
                        for (entry in doc.file
                            ?.history
                            .orEmpty()
                            .filter { it.action == "patrol" && it.result != "PASS" }) {
                            OutlinedButton(enabled = !busy, onClick = {
                                reportHazard("作业许可 " + doc.file?.number + " · 巡查 " + entry.operation + "　" + entry.input?.note)
                            }) { Text(time(entry.at) + " 巡查转隐患初报") }
                        }
                    }
                    for (v in doc.availableActions.orEmpty().filterNot { it.action == "stop" }) {
                        OutlinedButton(onClick = {
                            option = v
                            retry = null
                        }, enabled = !busy) {
                            Text(v.title + "　" + title(v.target))
                        }
                    }
                } else {
                    key(id, doc.file?.version, opt) {
                        permitForm(doc, opt, busy, online, store, badge, { camera = "badge" }) { input, pin, png, strokes ->
                            task {
                                val prepared =
                                    retry?.takeIf {
                                        it.copy(
                                            operation = input.operation,
                                            observed = input.observed,
                                            image = input.image,
                                            ink = input.ink,
                                        ) == input
                                    } ?: input
                                retry = prepared
                                if (!online) {
                                    withContext(Dispatchers.IO) { store.saveDraft(id, selected, prepared) }
                                    notice = "仅暂存原始记录。联网后重读、核实并签认。"
                                } else {
                                    ticket =
                                        withContext(Dispatchers.IO) {
                                            if (png != null && strokes != null && prepared.operation != uploaded) {
                                                store.uploadInk(requireNotNull(prepared.image), requireNotNull(prepared.ink), png, strokes)
                                                uploaded = prepared.operation
                                            }
                                            store.submit(id, selected, PermitCommand(prepared, pin, pass.takeIf { it.isNotEmpty() }))
                                        }
                                    notice = "已回读本次原件，须核对服务器状态。"
                                }
                                retry = null
                                option = null
                            }
                        }
                    }
                }
            }
        } else {
            if (online) {
                Button(enabled = !busy, onClick = {
                    task { contacts = withContext(Dispatchers.IO) { store.contacts() } }
                }) { Text("专业联系单与执行回执") }
            }
            if (board?.enabled == false) Text("模块停用，核实外部原件或查阅历史。")
            Text("清单时间 " + time(board?.asOf))
            for (row in board?.rows.orEmpty()) {
                OutlinedButton(enabled = !busy, onClick = { open(requireNotNull(row.id), false) }) {
                    Text(row.number + "　" + row.task + "　" + if (online) title(row.status) else "仅缓存")
                }
            }
        }
    }
}

@Composable
private fun permitForm(
    view: PermitView,
    option: PermitChoice,
    busy: Boolean,
    online: Boolean,
    store: PermitStore,
    badge: ProjectIdentity?,
    scan: () -> Unit,
    send: (PermitInput, String?, ByteArray?, ByteArray?) -> Unit,
) {
    val f = requireNotNull(view.file)
    val id = requireNotNull(f.id)
    val action = requireNotNull(option.action)
    val clauses = option.clauses.orEmpty()
    var note by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var lock by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf("") }
    var tool by remember { mutableStateOf("") }
    var shift by remember { mutableStateOf("") }
    var meter by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf("") }
    var taken by remember { mutableStateOf("") }
    var outcome by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("") }
    var person by remember { mutableStateOf("") }
    var company by remember { mutableStateOf("") }
    var matched by remember(badge) { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var drafts by remember { mutableStateOf<List<PermitInput>>(emptyList()) }
    var original by remember { mutableStateOf<PermitInput?>(null) }
    val confirmed = remember { mutableStateListOf<String>() }
    val gas = option.target?.toIntOrNull()?.let { f.plan?.gases?.getOrNull(it) }
    LaunchedEffect(option) {
        if (action == "gas" || action == "patrol") {
            drafts = withContext(Dispatchers.IO) { store.drafts(id, action) }.filter { it.target == option.target }
        }
    }
    Text(option.title + " · " + title(option.target), style = MaterialTheme.typography.titleMedium)
    if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
    for (draft in drafts) {
        OutlinedButton(onClick = {
            original = draft
            note = draft.note.orEmpty()
            outcome = draft.outcome.orEmpty()
            reading =
                draft.sample
                    ?.reading
                    ?.toPlainString()
                    .orEmpty()
            meter =
                draft.sample
                    ?.meter
                    ?.toString()
                    .orEmpty()
            taken =
                draft.sample
                    ?.taken
                    ?.atZoneSameInstant(ZoneId.of("Asia/Shanghai"))
                    ?.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                    .orEmpty()
        }) { Text("暂存于 " + time(draft.observed) + " · 第 " + draft.version + " 版 · 取回核对") }
    }
    if (gas != null && action.startsWith("gas")) {
        Text(listOf(gas.point, gas.medium, gas.item, gas.unit, gas.low, gas.high).joinToString("　"))
        val latest = f.readings.orEmpty().lastOrNull { it.sample?.index == option.target?.toIntOrNull() }
        if (latest != null) Text("最近读数 " + latest.sample?.reading + " " + time(latest.sample?.taken))
        if (action == "gas") {
            permitEntry("仪器台账标识", meter) { meter = it }
            permitEntry("北京时间 yyyy-MM-dd HH:mm", taken) { taken = it }
            OutlinedTextField(
                reading,
                { reading = it },
                label = { Text("原始读数 " + gas.unit) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        }
    }
    if (action in setOf("verify", "review-release", "patrol")) {
        Row {
            val results = if (action == "patrol") listOf("PASS", "ISSUE", "STOP") else listOf("PASS", "FAIL")
            for (value in results) {
                TextButton(onClick = { outcome = value }) {
                    Text(
                        (if (outcome == value) "已选 " else "") +
                            when (value) {
                                "ISSUE" -> "异常"
                                "STOP" -> "叫停"
                                else -> title(value)
                            },
                    )
                }
            }
        }
    }
    if (action in setOf("lock", "release", "personal-lock", "unlock")) permitEntry("锁号", lock) { lock = it }
    if (action in setOf("lock", "release")) permitEntry("牌号", tag) { tag = it }
    if (action == "tool-in") permitEntry("工具编号", tool) { tool = it }
    if (action == "handover") permitEntry("交班截止 yyyy-MM-dd HH:mm", shift) { shift = it }
    if (action == "change-member") {
        permitEntry("人员标识", person) { person = it }
        permitEntry("承包商单位标识（外来人员）", company) { company = it }
        for (code in listOf("GUARD", "WORKER", "TESTER", "DRIVER", "SIGNAL", "ELECTRICIAN", "WELDER", "CLIMBER")) {
            TextButton(onClick = { role = code }) { Text((if (role == code) "已选 " else "") + title(code)) }
        }
    }
    permitEntry("现场事实与依据", note) { note = it }
    for (clause in clauses) {
        Row {
            Checkbox(clause in confirmed, { checked ->
                if (checked) confirmed.add(clause) else confirmed.remove(clause)
            })
            Text(clause)
        }
    }
    val ready = !busy && note.isNotBlank() && confirmed.containsAll(clauses)

    fun submit(
        image: ByteArray? = null,
        ink: ByteArray? = null,
    ) {
        try {
            val data =
                PermitInput(
                    operation = original?.operation ?: store.next(),
                    version = f.version,
                    target = if (action == "tool-in") tool else option.target,
                    note = note,
                    outcome = outcome,
                    observed = original?.observed ?: store.now(),
                    lockNo = lock,
                    tagNo = tag,
                    shiftEnd = if (action == "handover") local(shift) else null,
                    sample =
                        if (action == "gas") {
                            PermitSample(
                                option.target?.toInt(),
                                UUID.fromString(meter),
                                requireNotNull(gas).unit,
                                reading.toBigDecimal(),
                                local(taken),
                            )
                        } else {
                            null
                        },
                    clauses = clauses,
                    image = image?.let { store.next() },
                    ink = ink?.let { store.next() },
                    pass = badge?.pass,
                    passVersion = badge?.version,
                    matched = matched,
                    member =
                        if (action == "change-member") {
                            PermitPerson(
                                UUID.fromString(person),
                                company.takeIf { it.isNotBlank() }?.let { UUID.fromString(it) },
                                role,
                            )
                        } else {
                            null
                        },
                )
            if (original != null && (
                    original?.sample != data.sample || original?.note != data.note ||
                        original?.outcome != data.outcome || original?.version != data.version
                )
            ) {
                message = "原稿内容或版本不符，不能覆盖。请重新进入并据实办理。"
                return
            }
            send(data, pin.takeIf { it.isNotEmpty() }, image, ink)
            pin = ""
        } catch (_: IllegalArgumentException) {
            message = "请核对标识、取样时间、数值与现场记录。"
        } catch (_: java.time.DateTimeException) {
            message = "时间应填写为年-月-日 时:分。"
        }
    }
    if (!online) {
        Button(enabled = ready && action in setOf("gas", "patrol"), onClick = { submit() }) { Text("暂存原始记录") }
    } else if (option.witness == true) {
        Button(enabled = !busy, onClick = scan) { Text("本人扫码核对准入证") }
        if (badge != null) {
            val photo =
                remember(badge) {
                    val bytes = Base64.decode(badge.photo, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            if (photo != null) {
                Image(photo.asImageBitmap(), "准入照片", Modifier.fillMaxWidth().height(144.dp))
                Row {
                    Checkbox(matched, { matched = it })
                    Text("见证人已现场核对本人 " + badge.name)
                }
                signatureInk(ready && matched) { png, strokes -> submit(png, strokes) }
            }
        }
    } else {
        signingPin(pin) { pin = it }
        Button(enabled = ready && pin.isNotBlank(), onClick = { submit() }) { Text("核实本版并签认") }
    }
}

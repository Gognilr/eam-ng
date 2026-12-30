@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.feature.inspection.ui

import android.app.Activity
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import com.plant.eam.app.device.QrRoute
import com.plant.eam.app.device.WatermarkLocation
import com.plant.eam.app.feature.inspection.data.ANOMALY_VIEW
import com.plant.eam.app.feature.inspection.data.CASE_VIEW
import com.plant.eam.app.feature.inspection.data.InspectionChanged
import com.plant.eam.app.feature.inspection.data.InspectionTicket
import com.plant.eam.app.feature.inspection.data.RepairEntry
import com.plant.eam.app.feature.inspection.data.RepairInput
import com.plant.eam.app.feature.inspection.data.RepairRepository
import com.plant.eam.app.feature.inspection.data.WORK_CREATE
import com.plant.eam.app.feature.inspection.data.WORK_EXECUTE
import com.plant.eam.app.feature.inspection.data.WORK_VIEW
import com.plant.eam.app.feature.inspection.data.executionLabels
import com.plant.eam.app.feature.inspection.data.repairRight
import com.plant.eam.app.feature.scan.data.assetRoute
import com.plant.eam.app.feature.verify.data.PlateMeta
import com.plant.eam.app.feature.verify.data.PlateShot
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.feature.verify.data.verificationSnapshot
import com.plant.eam.app.generated.model.CaseHint
import com.plant.eam.app.generated.model.ExecutionView
import com.plant.eam.app.generated.model.FieldOrder
import com.plant.eam.app.generated.model.PageResultDeskRow
import com.plant.eam.app.generated.model.RepairTarget
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal val workStates =
    mapOf(
        "DRAFT" to "草稿",
        "PENDING_TERRITORY" to "待属地确认",
        "PENDING_EVALUATION" to "待评估",
        "PENDING_APPROVAL" to "审批中",
        "PENDING_DISPATCH" to "待派工",
        "PENDING_TAKE" to "待接单",
        "PREPARING" to "待开工",
        "IN_PROGRESS" to "执行中",
        "SUSPENDED" to "暂停",
        "PENDING_ACCEPTANCE" to "待验收",
        "CLOSED" to "已关闭",
        "REJECTED" to "已驳回",
        "CANCELLED" to "已撤销",
    )

private val workActions =
    executionLabels +
        mapOf(
            "create" to "保存草稿",
            "submit" to "正式提交",
            "take" to "接单",
            "refuse" to "拒单",
            "territory-confirm" to "属地确认",
            "evaluate" to "专业评估",
            "dispatch" to "派工",
            "reassign" to "改派",
            "return" to "退回",
            "confirm-repair" to "维修判断",
            "confirm-shutdown" to "核对停机",
            "describe" to "改述现象",
            "cancel" to "撤销",
            "reject" to "评估驳回",
        )

private sealed interface RepairPage {
    data object Busy : RepairPage

    data object Scan : RepairPage

    data object Camera : RepairPage

    data object Form : RepairPage

    class Notice(
        val message: String,
    ) : RepairPage

    class Home(
        val entries: List<RepairEntry>,
        val list: PageResultDeskRow?,
        val number: Int,
    ) : RepairPage

    class Detail(
        val order: FieldOrder,
        val fromForm: Boolean = false,
    ) : RepairPage

    class Execute(
        val view: ExecutionView,
        val scan: String? = null,
        val photo: PlateMeta? = null,
        val action: String = "",
    ) : RepairPage

    class Arrival(
        val view: ExecutionView,
    ) : RepairPage

    class Capture(
        val view: ExecutionView,
        val action: String,
    ) : RepairPage

    class Preview(
        val bytes: ByteArray,
        val from: RepairPage,
    ) : RepairPage
}

@Composable
internal fun RepairScreen(
    app: EamApplication,
    ticket: InspectionTicket,
    initial: UUID?,
    anomaly: (UUID) -> Unit,
    exit: () -> Unit,
) {
    val activity = LocalContext.current as Activity
    val lifecycle = (activity as LifecycleOwner).lifecycle
    val scope = rememberCoroutineScope()
    val active = remember { AtomicBoolean(true) }
    var foreground by remember { mutableStateOf(lifecycle.currentState == Lifecycle.State.RESUMED) }
    val current = { active.get() && foreground && app.inspectionTicket === ticket && ticket.valid() }
    val store = remember { app.inspectionStore(ticket, current) }
    val service =
        remember {
            lazy { RepairRepository(ticket, app.inspectionApi(ticket, current), store, app.clock, current) }
        }
    val offline = ticket.epoch != null
    val canCreate = WORK_CREATE in ticket.repairRights
    var page by remember { mutableStateOf<RepairPage>(RepairPage.Busy) }
    var code by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf(false) }
    var person by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var priority by remember { mutableStateOf<String?>(null) }
    var phenomenon by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf<RepairTarget?>(null) }
    var cases by remember { mutableStateOf<List<CaseHint>?>(null) }
    var photos by remember { mutableStateOf<List<PlateMeta>>(emptyList()) }
    var remaining by remember { mutableStateOf(app.sessionRemainingMillis()) }

    fun leave() {
        active.set(false)
        page = RepairPage.Busy
        exit()
    }

    fun load(block: () -> RepairPage) {
        if (!current()) return
        page = RepairPage.Busy
        scope.launch {
            val next =
                try {
                    withContext(Dispatchers.IO) {
                        check(current())
                        block()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (http: MobileHttpResponseException) {
                    if (http.statusCode in setOf(401, 403, 426)) {
                        withContext(Dispatchers.IO) {
                            if (current()) runCatching { app.revokeInspection(ticket) }
                            if (ticket.valid()) app.handleHttpFailure(http)
                        }
                    }
                    RepairPage.Notice("办理条件、原件或权限已变化，请重读工单。未取得回执请按原号核对。")
                } catch (_: InspectionChanged) {
                    withContext(Dispatchers.IO) { if (current()) runCatching { app.revokeInspection(ticket) } }
                    RepairPage.Notice("身份或权限已变化，请重新同步。")
                } catch (_: IOException) {
                    RepairPage.Notice("连接中断。已发操作请从本机回执按原号恢复，勿重复报修。")
                } catch (_: Exception) {
                    RepairPage.Notice("资料或操作待核，请查看原单及本机记录。")
                }
            if (current()) page = next
        }
    }

    fun home(number: Int = 1) {
        reason = ""
        load {
            val list =
                if (offline) {
                    val snapshot = checkNotNull(app.activeOfflineSnapshot())
                    check(snapshot.verificationSnapshot(ticket.user, app.clock.instant()) == ticket.epoch)
                    val identity = snapshot.credentials.single { it.userId == ticket.user }
                    person = checkNotNull(identity.name).also { check(it.isNotBlank()) }
                    null
                } else {
                    person = service.value.user(WORK_VIEW)
                    service.value.list(number)
                }
            val entries =
                store.repairs().filter {
                    when {
                        offline && it.attempt != null -> false
                        else -> repairRight(it.input.action) in ticket.repairRights
                    }
                }
            if (!offline) entries.map { repairRight(it.input.action) }.distinct().forEach { service.value.user(it) }
            RepairPage.Home(entries, list, number)
        }
    }

    fun open(
        id: UUID,
        fromForm: Boolean = false,
    ) {
        reason = ""
        load { RepairPage.Detail(service.value.detail(id), fromForm) }
    }

    fun received(entry: RepairEntry): RepairPage {
        val id = service.value.send(entry)
        return if (entry.input.action == "refuse") {
            RepairPage.Notice("已收到拒单回执，工单已退回派工。可见范围以当前台账为准。")
        } else if (entry.input.action in executionLabels) {
            RepairPage.Execute(service.value.execution(id))
        } else {
            RepairPage.Detail(service.value.detail(id))
        }
    }

    fun send(input: RepairInput) {
        load {
            if (!offline) service.value.user(repairRight(input.action))
            val entry = store.startRepair(input, !offline)
            if (offline) {
                RepairPage.Notice("仅存本机，未提交。联网后请重新核对原单和实物。")
            } else {
                received(entry)
            }
        }
    }

    fun back() {
        when (val shown = page) {
            is RepairPage.Home, RepairPage.Busy -> leave()
            RepairPage.Camera, RepairPage.Scan -> page = RepairPage.Form
            is RepairPage.Execute -> open(checkNotNull(shown.view.id))
            is RepairPage.Capture -> page = RepairPage.Execute(shown.view)
            is RepairPage.Arrival -> page = RepairPage.Execute(shown.view)
            is RepairPage.Preview -> page = shown.from
            is RepairPage.Detail -> if (shown.fromForm) page = RepairPage.Form else home()
            else -> home()
        }
    }

    DisposableEffect(ticket) {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val prior = activity.window.attributes.flags and secure != 0
        activity.window.addFlags(secure)
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> foreground = false
                    Lifecycle.Event.ON_RESUME -> foreground = true
                    Lifecycle.Event.ON_STOP -> leave()
                    else -> Unit
                }
            }
        lifecycle.addObserver(observer)
        onDispose {
            active.set(false)
            lifecycle.removeObserver(observer)
            if (!prior) activity.window.clearFlags(secure)
        }
    }
    BackHandler { back() }
    LaunchedEffect(ticket) {
        var entered = false
        while (active.get() && ticket.valid() && app.inspectionTicket === ticket) {
            if (foreground && !entered) {
                entered = true
                if (initial == null) home() else open(initial)
            }
            remaining = app.sessionRemainingMillis()
            delay(1000)
        }
        if (active.get()) leave()
    }
    if (!current()) return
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
            FieldButton("返回") { back() }
            if (ticket.registration.mode == TerminalMode.SHARED) {
                remaining?.let { FieldText("共用终端 · 剩余 " + it.coerceAtLeast(0) / 1000 + " 秒") }
            }
            when (val shown = page) {
                RepairPage.Busy -> {
                    FieldText("正在核对本人、本机和工单原件…")
                }

                is RepairPage.Notice -> {
                    FieldText(shown.message, warning = true)
                    FieldButton("查看工单与本机记录") { home() }
                }

                is RepairPage.Arrival -> {
                    QrScanScreen({ back() }, { back() }) { raw ->
                        val scanned =
                            when (val route = assetRoute(raw)) {
                                is QrRoute.Equipment -> route.code
                                is QrRoute.Location -> route.code
                                else -> null
                            }
                        page = RepairPage.Execute(shown.view, scan = scanned, action = "arrive")
                    }
                }

                is RepairPage.Capture -> {
                    CameraPermissionGate {
                        val document = checkNotNull(shown.view.number)
                        FieldPhotoCapture(
                            app.clock,
                            WatermarkLocation.Inspection(document, checkNotNull(shown.view.equipmentCode)),
                            person,
                            document,
                            executionLabels.getValue(shown.action),
                            { at, bytes ->
                                if (page === shown) {
                                    load {
                                        val shot = PlateShot.capture(at, bytes)
                                        store.retain(shot)
                                        RepairPage.Execute(shown.view, photo = shot.meta, action = shown.action)
                                    }
                                }
                            },
                            { back() },
                        )
                    }
                }

                RepairPage.Scan -> {
                    QrScanScreen({ back() }, { back() }) { raw ->
                        when (val route = assetRoute(raw)) {
                            is QrRoute.Equipment -> {
                                code = route.code
                                tag = false
                            }

                            is QrRoute.Location -> {
                                code = route.code
                                tag = true
                            }

                            else -> {
                                code = ""
                            }
                        }
                        page = RepairPage.Form
                    }
                }

                RepairPage.Camera -> {
                    val document = target?.code ?: code.trim()
                    CameraPermissionGate {
                        FieldPhotoCapture(
                            app.clock,
                            WatermarkLocation.Inspection(document, target?.name ?: document),
                            person,
                            document,
                            "故障报修",
                            { at, bytes ->
                                if (page == RepairPage.Camera) {
                                    load {
                                        val shot = PlateShot.capture(at, bytes)
                                        store.retain(shot)
                                        photos = photos + shot.meta
                                        RepairPage.Form
                                    }
                                }
                            },
                            { page = RepairPage.Form },
                        )
                    }
                }

                is RepairPage.Preview -> {
                    val bitmap = remember(shown) { BitmapFactory.decodeByteArray(shown.bytes, 0, shown.bytes.size) }
                    if (bitmap != null) {
                        Image(bitmap.asImageBitmap(), "报修原件", Modifier.fillMaxWidth())
                    } else {
                        FieldText("照片无法读取", warning = true)
                    }
                }

                else -> {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        when (shown) {
                            is RepairPage.Home -> {
                                if (canCreate) {
                                    FieldButton(if (offline) "本机采集报修" else "现场报修", main = true) {
                                        code = ""
                                        tag = false
                                        target = null
                                        cases = null
                                        text = ""
                                        photos = emptyList()
                                        priority = null
                                        phenomenon = null
                                        page = RepairPage.Form
                                    }
                                }
                                if (offline && WORK_EXECUTE in ticket.repairRights) {
                                    localWorkNote { send(it) }
                                }
                                FieldText("本机记录", strong = true)
                                shown.entries.forEach { entry ->
                                    val input = entry.input
                                    entry.attempt?.let { transfer ->
                                        FieldText("原操作 " + entry.key + " · 附件 " + transfer.photoIndex + "/" + input.photos.size)
                                        if (entry.pending || transfer.step == VerificationStep.REJECTED) {
                                            input.photos.forEach { photo ->
                                                FieldButton("核对留存照片") { load { RepairPage.Preview(store.photo(photo), shown) } }
                                            }
                                        }
                                    }
                                    when {
                                        entry.attempt == null -> {
                                            val label =
                                                if (input.action == "collect-work") {
                                                    "工单"
                                                } else if (input.localTag) {
                                                    "位号"
                                                } else {
                                                    "设备"
                                                }
                                            FieldText("未提交 · $label " + input.subject + " · " + input.text + " · " + entry.collected)
                                            if (!offline) {
                                                FieldText("此为离线采集原件。办理前请重新核对原单、时间、实物与照片。")
                                            }
                                            entry.input.photos.forEach { meta ->
                                                FieldButton("查看采集照片") { load { RepairPage.Preview(store.photo(meta), shown) } }
                                            }
                                        }

                                        entry.pending -> {
                                            FieldButton("原号恢复 · " + workActions[input.action] + " · " + entry.collected) {
                                                load { received(entry) }
                                            }
                                        }

                                        entry.attempt.step == VerificationStep.REJECTED -> {
                                            FieldText("未受理，请查原单 · " + entry.collected)
                                        }

                                        entry.result != null && input.action == "refuse" -> {
                                            FieldText("已收到拒单回执 · " + entry.collected)
                                        }

                                        entry.result != null -> {
                                            FieldButton("查回 " + workActions[input.action] + " · " + entry.collected) {
                                                open(UUID.fromString(entry.result))
                                            }
                                        }

                                        else -> {
                                            Unit
                                        }
                                    }
                                }
                                if (offline) {
                                    FieldText("离线仅采集，不能接单、提交或签名。", warning = true)
                                } else {
                                    FieldButton("刷新我的工单") { home() }
                                    val list = checkNotNull(shown.list)
                                    if (list.items.isNullOrEmpty()) FieldText("当前没有可见的本人或本单位待接工单。")
                                    list.items.orEmpty().forEach { r ->
                                        HorizontalDivider()
                                        FieldText(
                                            listOfNotNull(r.docNo, workStates[r.status], r.equipmentCode, r.tagNo).joinToString(" · "),
                                            strong = true,
                                        )
                                        FieldText(r.symptom.orEmpty())
                                        r.responseDueAt?.let { FieldText("响应截止 " + moment(it), warning = r.responseOverdue == true) }
                                        r.id?.let { id -> FieldButton("核对并办理") { open(id) } }
                                    }
                                    if (shown.number > 1) FieldButton("上一页") { home(shown.number - 1) }
                                    if (shown.number * (list.propertySize ?: 0L) < (list.total ?: 0L)) {
                                        FieldButton("下一页") { home(shown.number + 1) }
                                    }
                                }
                            }

                            RepairPage.Form -> {
                                val actual = target
                                if (actual == null) {
                                    FieldButton("扫描设备或位号", enabled = photos.isEmpty()) { page = RepairPage.Scan }
                                    FieldButton(if (tag) "改用设备编码" else "改用位号", enabled = photos.isEmpty()) {
                                        tag = !tag
                                        code = ""
                                    }
                                    OutlinedTextField(
                                        code,
                                        { code = it },
                                        Modifier.fillMaxWidth(),
                                        enabled = photos.isEmpty(),
                                        label = { Text(if (tag) "位号" else "设备编码") },
                                    )
                                    if (!offline) {
                                        FieldButton("核对实物和安装", enabled = code.isNotBlank()) {
                                            load {
                                                target = service.value.target(code, tag)
                                                RepairPage.Form
                                            }
                                        }
                                    }
                                } else {
                                    FieldText(listOfNotNull(actual.code, actual.name, actual.tag).joinToString(" · "), strong = true)
                                    FieldText("发生时刻 " + moment(actual.occurredAt))
                                    actual.phenomena.orEmpty().forEach { p ->
                                        FieldButton(p.name.orEmpty(), main = phenomenon == p.code) {
                                            cases = null
                                            phenomenon = if (phenomenon == p.code) null else p.code
                                        }
                                    }
                                    val selected = phenomenon
                                    val asset = actual.equipmentId
                                    if (CASE_VIEW in ticket.repairRights && selected != null && asset != null) {
                                        FieldButton("查看同类设备的已发布案例") {
                                            load {
                                                service.value.user(CASE_VIEW)
                                                cases = service.value.similar(asset, selected)
                                                RepairPage.Form
                                            }
                                        }
                                        cases?.let { matches ->
                                            if (matches.isEmpty()) FieldText("当前没有可见的相似案例。")
                                            matches.forEach { c ->
                                                FieldText(listOfNotNull(c.title, c.docNo).joinToString(" · "), strong = true)
                                                FieldText("原记录原因 " + c.cause.orEmpty())
                                                FieldText("处理措施 " + c.measure.orEmpty())
                                                c.orderId?.let { id -> FieldButton("核对来源工单") { open(id, fromForm = true) } }
                                            }
                                        }
                                    }
                                    FieldText("优先级 · 未选时使用工单配置")
                                    actual.priorities.orEmpty().forEach { p ->
                                        FieldButton(p.name.orEmpty(), main = priority == p.code) {
                                            priority = if (priority == p.code) null else p.code
                                        }
                                    }
                                }
                                if (offline || actual != null) {
                                    OutlinedTextField(text, { text = it.take(500) }, Modifier.fillMaxWidth(), label = { Text("现场现象或补充说明") })
                                    FieldButton("拍摄水印照片", enabled = code.isNotBlank() && person.isNotBlank()) { page = RepairPage.Camera }
                                    photos.forEachIndexed { index, meta ->
                                        FieldButton("核对照片 " + (index + 1)) { load { RepairPage.Preview(store.photo(meta), shown) } }
                                        FieldButton("移除照片 " + (index + 1)) { photos = photos - meta }
                                    }
                                    val symptom =
                                        text.trim().ifBlank {
                                            actual
                                                ?.phenomena
                                                ?.find { it.code == phenomenon }
                                                ?.name
                                                .orEmpty()
                                        }
                                    FieldButton(
                                        if (offline) "仅存本机" else "保存草稿并查回",
                                        main = true,
                                        enabled = code.isNotBlank() && symptom.isNotBlank(),
                                    ) {
                                        send(
                                            RepairInput(
                                                actual?.equipmentId?.toString() ?: code.trim(),
                                                "create",
                                                symptom,
                                                location = actual?.locationId?.toString(),
                                                installation = actual?.installationId?.toString(),
                                                occurred = actual?.occurredAt?.toString(),
                                                priority = priority,
                                                phenomenon = phenomenon,
                                                photos = photos,
                                                localTag = offline && tag,
                                            ),
                                        )
                                    }
                                }
                            }

                            is RepairPage.Execute -> {
                                executionForm(
                                    shown.view,
                                    shown.action,
                                    shown.scan,
                                    shown.photo,
                                    { page = RepairPage.Arrival(shown.view) },
                                    { page = RepairPage.Capture(shown.view, it) },
                                    { open(it) },
                                    { file ->
                                        load {
                                            val image = service.value.photo(checkNotNull(shown.view.id), file)
                                            RepairPage.Preview(Base64.getDecoder().decode(checkNotNull(image.base64)), shown)
                                        }
                                    },
                                    { send(it) },
                                )
                            }

                            is RepairPage.Detail -> {
                                val detail = shown.order
                                val row = checkNotNull(detail.row)
                                val id = checkNotNull(row.id)
                                FieldText(listOfNotNull(row.docNo, workStates[row.status], row.priority).joinToString(" · "), strong = true)
                                FieldText(listOfNotNull(row.equipmentCode, row.tagNo, row.unit).joinToString(" / "))
                                FieldText(row.symptom.orEmpty())
                                row.responseDueAt?.let { FieldText("响应截止 " + moment(it), warning = row.responseOverdue == true) }
                                row.finishDueAt?.let { FieldText("完成截止 " + moment(it)) }
                                row.takenAt?.let {
                                    FieldText("接单 " + moment(it))
                                    FieldButton("执行、领退与验收记录", main = true) {
                                        load { RepairPage.Execute(service.value.execution(id)) }
                                    }
                                }
                                detail.notice?.let { FieldText(it) }
                                if (ANOMALY_VIEW in ticket.anomalyRights) {
                                    detail.anomalyId?.let { source -> FieldButton("查原异常及读数") { anomaly(source) } }
                                }
                                detail.reportPhotos.orEmpty().forEachIndexed { index, file ->
                                    FieldButton("报修照片 " + (index + 1)) {
                                        load {
                                            val photo = service.value.photo(id, file)
                                            RepairPage.Preview(Base64.getDecoder().decode(checkNotNull(photo.base64)), shown)
                                        }
                                    }
                                }
                                val actions = if (shown.fromForm) emptyList() else detail.availableActions.orEmpty()
                                if ("refuse" in actions) {
                                    OutlinedTextField(
                                        reason,
                                        { reason = it.take(500) },
                                        Modifier.fillMaxWidth(),
                                        label = { Text("拒单时填写原因") },
                                    )
                                }
                                actions.forEach { action ->
                                    FieldButton(
                                        workActions[action] ?: action,
                                        main = action != "refuse",
                                        enabled = action != "refuse" || reason.isNotBlank(),
                                    ) {
                                        send(
                                            RepairInput(
                                                id.toString(),
                                                action,
                                                if (action ==
                                                    "refuse"
                                                ) {
                                                    reason.trim()
                                                } else {
                                                    ""
                                                },
                                                detail.version,
                                            ),
                                        )
                                    }
                                }
                                FieldButton("重读原单") { open(id, shown.fromForm) }
                                detail.steps.orEmpty().asReversed().forEach { step ->
                                    HorizontalDivider()
                                    FieldText(
                                        listOfNotNull(
                                            moment(step.at),
                                            workActions[step.action] ?: step.action,
                                            workStates[step.status],
                                            step.reason,
                                        ).joinToString(" · "),
                                    )
                                }
                            }

                            else -> {
                                Unit
                            }
                        }
                    }
                }
            }
        }
    }
}

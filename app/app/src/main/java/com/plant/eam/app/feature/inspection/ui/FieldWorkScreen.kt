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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import com.plant.eam.app.feature.inspection.data.CARE_RECORD
import com.plant.eam.app.feature.inspection.data.COMPLIANCE_EXECUTE
import com.plant.eam.app.feature.inspection.data.FieldEntry
import com.plant.eam.app.feature.inspection.data.FieldInput
import com.plant.eam.app.feature.inspection.data.FieldRepository
import com.plant.eam.app.feature.inspection.data.HAZARD_REPORT
import com.plant.eam.app.feature.inspection.data.HAZARD_VIEW
import com.plant.eam.app.feature.inspection.data.InspectionAccess
import com.plant.eam.app.feature.inspection.data.InspectionChanged
import com.plant.eam.app.feature.inspection.data.InspectionTicket
import com.plant.eam.app.feature.inspection.data.LUBE_EXECUTE
import com.plant.eam.app.feature.inspection.data.RUN_RECORD
import com.plant.eam.app.feature.inspection.data.fieldInput
import com.plant.eam.app.feature.inspection.data.governanceActions
import com.plant.eam.app.feature.scan.data.assetRoute
import com.plant.eam.app.feature.verify.data.PlateMeta
import com.plant.eam.app.feature.verify.data.PlateShot
import com.plant.eam.app.feature.verify.data.verificationSnapshot
import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.AnomalyPhoto
import com.plant.eam.app.generated.model.CareInput
import com.plant.eam.app.generated.model.CareValue
import com.plant.eam.app.generated.model.FieldReading
import com.plant.eam.app.generated.model.FieldRun
import com.plant.eam.app.generated.model.FieldWindow
import com.plant.eam.app.generated.model.HazardChoice
import com.plant.eam.app.generated.model.HazardDecision
import com.plant.eam.app.generated.model.HazardDesk
import com.plant.eam.app.generated.model.HazardFieldInput
import com.plant.eam.app.generated.model.HazardHistory
import com.plant.eam.app.generated.model.HazardPhoto
import com.plant.eam.app.generated.model.HazardReport
import com.plant.eam.app.generated.model.InspectionDesk
import com.plant.eam.app.generated.model.LubeInput
import com.plant.eam.app.generated.model.LubeWindow
import com.plant.eam.app.generated.model.Participant
import com.plant.eam.app.generated.model.PmDeferral
import com.plant.eam.app.generated.model.RunEventCreate
import com.plant.eam.app.generated.model.SpecialInput
import com.plant.eam.app.generated.model.SwitchCommand
import com.plant.eam.app.generated.model.SwitchTask
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private const val LOCATION_NOTE_LIMIT = 500

private class FieldDraft {
    var id by mutableStateOf("")
    var code by mutableStateOf("")
    var location by mutableStateOf(false)
    var outgoing by mutableStateOf<UUID?>(null)
    var incoming by mutableStateOf<UUID?>(null)
    var confirmed by mutableStateOf(false)
    var uid by mutableStateOf<String?>(null)
    var text by mutableStateOf("")
    var selection by mutableStateOf("")
    var involved by mutableStateOf<List<Participant>>(emptyList())
    var category by mutableStateOf<String?>(null)
    var level by mutableStateOf<String?>(null)
    var seq by mutableStateOf(0)
    var layer by mutableStateOf("")
    var action by mutableStateOf("")
    var values by mutableStateOf<Map<String, String>>(emptyMap())
    var photos by mutableStateOf<Map<String, List<PlateMeta>>>(emptyMap())
    var capture by mutableStateOf<String?>(null)
    var preview by mutableStateOf<PlateMeta?>(null)
    var scan by mutableStateOf(false)
    var occurred by mutableStateOf<OffsetDateTime?>(null)
    var original by mutableStateOf<UUID?>(null)

    fun switchTo(key: String) {
        id = key
        outgoing = null
        incoming = null
        confirmed = false
        uid = null
        photos = emptyMap()
        values = emptyMap()
        text = ""
        selection = ""
        code = ""
        category = null
        involved = emptyList()
        level = null
        seq = 0
        layer = ""
        action = ""
        occurred = null
        preview = null
        location = false
        original = null
    }

    fun attachments(slot: String) = photos[slot].orEmpty().map { AnomalyPhoto(UUID.fromString(it.fileId), it.sha256) }

    fun hazardPhotos() = photos["hazard"].orEmpty().map { HazardPhoto(UUID.fromString(it.fileId), it.sha256) }
}

private class FieldData {
    var compliance by mutableStateOf<FieldWindow?>(null)
    var lube by mutableStateOf<LubeWindow?>(null)
    var runs by mutableStateOf<FieldRun?>(null)
    var switches by mutableStateOf<List<SwitchTask>>(emptyList())
    var special by mutableStateOf<InspectionDesk?>(null)
    var care by mutableStateOf<InspectionDesk?>(null)
    var history by mutableStateOf<HazardHistory?>(null)
    var picture by mutableStateOf<android.graphics.Bitmap?>(null)
    var points by mutableStateOf<String?>(null)
    var hazards by mutableStateOf<HazardDesk?>(null)
    var behaviors by mutableStateOf<List<HazardChoice>>(emptyList())
    var own by mutableStateOf<Pair<UUID, UUID>?>(null)
    var ledger by mutableStateOf<List<FieldEntry>>(emptyList())
}

@Composable
internal fun FieldWorkScreen(
    app: EamApplication,
    ticket: InspectionTicket,
    patrolNote: String? = null,
    exit: () -> Unit,
) {
    val activity = LocalContext.current as Activity
    val lifecycle = (activity as LifecycleOwner).lifecycle
    val scope = rememberCoroutineScope()
    val active = remember { AtomicBoolean(true) }
    var foreground by remember { mutableStateOf(lifecycle.currentState == Lifecycle.State.RESUMED) }
    val current = { active.get() && foreground && app.inspectionTicket === ticket && ticket.valid() }
    val store = remember { app.inspectionStore(ticket, current) }
    val repository = remember { lazy { FieldRepository(ticket, app.inspectionApi(ticket, current), store, app.clock, current) } }
    val offline = ticket.epoch != null
    val rights = ticket.fieldRights
    var data by remember { mutableStateOf(FieldData()) }
    var draft by remember { mutableStateOf(FieldDraft()) }
    var page by remember { mutableStateOf("home") }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var person by remember { mutableStateOf("") }
    val now = { OffsetDateTime.ofInstant(app.clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS) }

    fun leave() {
        active.set(false)
        data = FieldData()
        draft = FieldDraft()
        person = ""
        exit()
    }

    fun load(operation: () -> Unit) {
        if (busy || !current()) return
        busy = true
        notice = ""
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    check(current())
                    operation()
                    check(current())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                data = FieldData()
                draft = FieldDraft()
                page = "home"
                val http = failure as? MobileHttpResponseException
                if (failure is InspectionChanged || (http != null && http.statusCode in setOf(401, 403, 426))) {
                    withContext(Dispatchers.IO) {
                        if (current()) runCatching { app.revokeInspection(ticket) }
                        if (http != null && ticket.valid()) app.handleHttpFailure(http)
                    }
                    leave()
                } else {
                    notice =
                        if (http?.statusCode == java.net.HttpURLConnection.HTTP_CONFLICT) {
                            "版本、点位或启停顺序冲突。请重新读取原件，连续启动须明确确认上次停机时间。"
                        } else {
                            "本次未确认。请先核对原件与本机回执，缺失照片须补齐。"
                        }
                }
            } finally {
                busy = false
            }
        }
    }

    fun home() {
        draft = FieldDraft()
        data = FieldData()
        page = "home"
    }

    fun open(
        next: String,
        right: String,
        patrol: String? = null,
    ) {
        load {
            check(right in rights)
            val result = FieldData()
            if (offline) {
                check(
                    (next == "mine" && right == HAZARD_REPORT) || (next == "lube" && right == LUBE_EXECUTE) ||
                        (next == "compliance" && right == COMPLIANCE_EXECUTE),
                )
                val snapshot = checkNotNull(app.activeOfflineSnapshot())
                check(snapshot.verificationSnapshot(ticket.user, app.clock.instant()) == ticket.epoch)
                if (next == "compliance") {
                    result.compliance = store.compliance(checkNotNull(ticket.epoch)).also { check(it.actor == ticket.user) }
                }
                if (next == "lube") result.lube = store.lubrication(checkNotNull(ticket.epoch))
                val identity = snapshot.credentials.single { it.userId == ticket.user }
                person = checkNotNull(identity.name).also { check(it.isNotBlank()) }
            } else {
                val repo = repository.value
                person = repo.user(right)
                when (next) {
                    "switch" -> {
                        result.switches = repo.switches()
                    }

                    "special" -> {
                        result.special = repo.special()
                    }

                    "care" -> {
                        result.care = repo.care()
                    }

                    "compliance" -> {
                        val window = repo.compliance()
                        repo.user(COMPLIANCE_EXECUTE)
                        app.activeOfflineSnapshot()?.verificationSnapshot(ticket.user, app.clock.instant())?.let {
                            store.saveCompliance(it, window)
                        }
                        result.compliance = window
                    }

                    "lube" -> {
                        val window = repo.lubrication()
                        repo.user(LUBE_EXECUTE)
                        app.activeOfflineSnapshot()?.verificationSnapshot(ticket.user, app.clock.instant())?.let {
                            store.saveLubrication(it, window)
                        }
                        result.lube = window
                    }

                    "mine", "verify" -> {
                        result.hazards = repo.hazards(next == "mine")
                        if (next == "mine") result.points = repo.tools().personalPoints?.toPlainString()
                        if (result.hazards
                                ?.reports
                                .orEmpty()
                                .any { "verify" in it.availableActions.orEmpty() }
                        ) {
                            result.own = repo.ownResponsibility()
                            result.behaviors = repo.tools().behaviors.orEmpty()
                        }
                    }
                }
                repo.user(right)
            }
            check(current())
            draft = FieldDraft().also { if (next == "mine" && patrol != null) it.text = patrol }
            data = result
            page = next
        }
    }

    fun post(
        input: FieldInput,
        credential: String?,
    ) {
        load {
            if (!offline) repository.value.user(input.right)
            if (offline && input.action == "compliance") {
                val snapshot = checkNotNull(app.activeOfflineSnapshot())
                check(snapshot.verificationSnapshot(ticket.user, app.clock.instant()) == ticket.epoch && input.right in rights)
                val window = store.compliance(checkNotNull(ticket.epoch))
                check(window.actor == ticket.user && window.tasks.orEmpty().any { it.id.toString() == input.subject })
            }
            if (offline && input.action == "lube") {
                val snapshot = checkNotNull(app.activeOfflineSnapshot())
                check(snapshot.verificationSnapshot(ticket.user, app.clock.instant()) == ticket.epoch && input.right in rights)
                check(
                    store
                        .lubrication(checkNotNull(ticket.epoch))
                        .items
                        .orEmpty()
                        .any { it.id.toString() == input.subject },
                )
            }
            val entry = store.startField(input, !offline)
            val message = if (offline) "仅保存本人本机采集稿。联网后重新核对，尚未上报。" else repository.value.send(entry, credential)
            if (current()) {
                home()
                notice = message
            }
        }
    }

    fun send(input: FieldInput) = post(input, null)

    fun back() {
        when {
            busy -> leave()
            data.picture != null -> data.picture = null
            draft.preview != null -> draft.preview = null
            draft.capture != null -> draft.capture = null
            draft.scan -> draft.scan = false
            page != "home" -> home()
            else -> leave()
        }
    }
    DisposableEffect(activity, ticket) {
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
        if (patrolNote != null && !offline && HAZARD_REPORT in rights) open("mine", HAZARD_REPORT, patrolNote)
        while (active.get() && ticket.valid() && app.inspectionTicket === ticket) delay(1000)
        if (active.get()) leave()
    }
    if (!current()) return
    Surface(Modifier.fillMaxSize(), color = Color(0xFFF8F7F3), contentColor = Color(0xFF1C1D1A)) {
        val slot = draft.capture
        val preview = draft.preview
        when {
            busy -> {
                FieldText("正在核对本人、本机和原件…")
            }

            data.picture != null -> {
                Column(Modifier.safeDrawingPadding().padding(12.dp)) {
                    FieldButton("返回原件") { data.picture = null }
                    data.picture?.let { Image(it.asImageBitmap(), "隐患整改证据", Modifier.fillMaxWidth()) }
                }
            }

            preview != null -> {
                var bitmap by remember(preview) { mutableStateOf<android.graphics.Bitmap?>(null) }
                var failed by remember(preview) { mutableStateOf(false) }
                LaunchedEffect(preview) {
                    val decoded =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val bytes = store.photo(preview)
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            }.getOrNull()
                        }
                    if (current()) {
                        bitmap = decoded
                        failed = decoded == null
                    }
                }
                Column(Modifier.safeDrawingPadding().padding(12.dp)) {
                    FieldButton("返回核对") { draft.preview = null }
                    if (failed) FieldText("照片缺失或损坏，请核对采集原件", warning = true)
                    bitmap?.let { Image(it.asImageBitmap(), "本机采集照片", Modifier.fillMaxWidth()) }
                }
            }

            slot != null -> {
                CameraPermissionGate {
                    val document = draft.code.ifBlank { draft.id }
                    FieldPhotoCapture(
                        app.clock,
                        WatermarkLocation.Inspection(document, document),
                        person,
                        document,
                        if (slot == "hazard") "隐患随手拍" else "现场检查",
                        { at, bytes ->
                            load {
                                val shot = PlateShot.capture(at, bytes)
                                store.retain(shot)
                                draft.photos = draft.photos + (slot to (draft.photos[slot].orEmpty() + shot.meta))
                                draft.capture = null
                            }
                        },
                        { draft.capture = null },
                    )
                }
            }

            draft.scan -> {
                QrScanScreen({ draft.scan = false }, { draft.scan = false }) { raw ->
                    when (val route = assetRoute(raw)) {
                        is QrRoute.Equipment -> {
                            draft.code = route.code
                            draft.location = false
                        }

                        is QrRoute.Location -> {
                            draft.code = route.code
                            draft.location = true
                        }

                        else -> {
                            draft.code = ""
                        }
                    }
                    draft.scan = false
                }
            }

            else -> {
                Column(
                    Modifier
                        .safeDrawingPadding()
                        .imePadding()
                        .widthIn(max = 720.dp)
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FieldButton("返回") { back() }
                    if (notice.isNotEmpty()) FieldText(notice, warning = true)
                    when (page) {
                        "home" -> {
                            FieldText("现场办理", strong = true)
                            if (InspectionAccess.EXECUTE in rights) {
                                if (RUN_RECORD in rights) FieldButton("本班主备切换") { open("switch", InspectionAccess.EXECUTE) }
                                FieldButton("本单位专项检查") { open("special", InspectionAccess.EXECUTE) }
                            }
                            if (RUN_RECORD in rights) FieldButton("实物启停与运行履历") { open("run", RUN_RECORD) }
                            if (COMPLIANCE_EXECUTE in rights) {
                                FieldButton(if (offline) "检验 · 本机已下载任务" else "自检与器具使用前检查") {
                                    open("compliance", COMPLIANCE_EXECUTE)
                                }
                            }
                            if (LUBE_EXECUTE in rights) {
                                FieldButton(if (offline) "润滑 · 本机已下载任务" else "润滑 · 换油与补油") {
                                    open("lube", LUBE_EXECUTE)
                                }
                            }
                            if (CARE_RECORD in rights) FieldButton("特护参数与联合检查") { open("care", CARE_RECORD) }
                            if (HAZARD_REPORT in
                                rights
                            ) {
                                FieldButton(if (offline) "随手拍 · 仅采集" else "随手拍与我的上报") { open("mine", HAZARD_REPORT) }
                            }
                            if (HAZARD_VIEW in rights) FieldButton("隐患核实、整改与验收") { open("verify", HAZARD_VIEW) }
                            FieldButton("本机回执与原号续传") {
                                load {
                                    val rows =
                                        store.fieldEntries().filter {
                                            it.input.right in rights &&
                                                (
                                                    !offline || it.attempt == null ||
                                                        (it.input.action in setOf("lube", "compliance") && it.pending)
                                                )
                                        }
                                    val visible = if (offline) rows else repository.value.visibleEntries(rows)
                                    data.ledger =
                                        visible.filterNot { entry ->
                                            entry.attempt == null &&
                                                rows.any { it.input.draftKey == entry.key && (it.pending || it.result != null) }
                                        }
                                    page = "ledger"
                                }
                            }
                        }

                        "ledger" -> {
                            data.ledger.forEach { entry ->
                                if (entry.input.action == "compliance") FieldText("检验任务 · " + entry.input.subject)
                                if (entry.input.action == "lube") FieldText("润滑任务 · " + entry.input.subject)
                                FieldText(
                                    entry.collected + " · " +
                                        (
                                            entry.result ?: if (entry.attempt == null) {
                                                "未上报"
                                            } else if (entry.pending) {
                                                "未确认"
                                            } else {
                                                "已拒绝"
                                            }
                                        ),
                                )
                                entry.attempt?.let { op ->
                                    FieldText("原号 " + op.opId + " · 附件 " + op.photoIndex + "/" + entry.input.photos.size)
                                }
                                entry.input.photos.forEachIndexed { index, photo ->
                                    FieldButton("核对留存照片 " + (index + 1)) { draft.preview = photo }
                                }
                                var pin by remember(entry.key) { mutableStateOf("") }
                                val signing = entry.input.action == "accept"
                                if (entry.pending && !offline && signing) {
                                    FieldText("上次验收结果未明，请核对原件后用本人 PIN 按原号恢复。")
                                    PinField(pin) { pin = it }
                                }
                                if (entry.pending && !offline) {
                                    FieldButton("按原号续传", enabled = !signing || pin.isNotBlank()) {
                                        val credential = pin.takeIf { signing }
                                        pin = ""
                                        load {
                                            val message = repository.value.send(entry, credential)
                                            home()
                                            notice = message
                                        }
                                    }
                                }
                                if (entry.attempt == null && !offline && entry.input.action == "hazard") {
                                    FieldButton("重新核对采集稿") {
                                        load {
                                            val repo = repository.value
                                            person = repo.user(HAZARD_REPORT)
                                            val captured =
                                                Serializer.kotlinxSerializationJson.decodeFromString<HazardReport>(
                                                    entry.input.body,
                                                )
                                            val fresh = FieldData()
                                            fresh.hazards = repo.hazards(true)
                                            data = fresh
                                            draft =
                                                FieldDraft().apply {
                                                    this.original = UUID.fromString(entry.key)
                                                    code = captured.code.orEmpty()
                                                    location = captured.location == true
                                                    text = captured.description.orEmpty()
                                                    occurred = captured.foundAt
                                                    photos = mapOf("hazard" to entry.input.photos)
                                                }
                                            page = "mine"
                                        }
                                    }
                                }
                            }
                        }

                        "run" -> {
                            RunForm(data.runs, draft, now, { code ->
                                load {
                                    repository.value.user(RUN_RECORD)
                                    data.runs = repository.value.machine(code)
                                    draft = FieldDraft()
                                }
                            }, ::send)
                        }

                        "switch" -> {
                            SwitchForm(data.switches, draft, now, ::send)
                        }

                        "special" -> {
                            SpecialForm(data.special, draft, now, ::send)
                        }

                        "compliance" -> {
                            ComplianceForm(data.compliance, draft, now, offline, ::send)
                        }

                        "lube" -> {
                            LubeForm(data.lube, draft, now, offline, ::send) { request ->
                                load {
                                    val result = repository.value.delay(request)
                                    home()
                                    notice = result
                                }
                            }
                        }

                        "care" -> {
                            CareForm(data.care, draft, now, ::send)
                        }

                        "mine", "verify" -> {
                            data.points?.let { FieldText("本年度累计积分 " + it, strong = true) }
                            HazardForm(
                                data.hazards,
                                data.own,
                                draft,
                                page == "mine",
                                offline,
                                now,
                                ::send,
                                ::post,
                                data.history,
                                data.behaviors,
                                { id ->
                                    load {
                                        val original = repository.value.history(id)
                                        repository.value.user(HAZARD_VIEW)
                                        data.history = original
                                    }
                                },
                                { id, file ->
                                    load {
                                        val bytes = repository.value.photo(id, file)
                                        data.picture = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

private typealias SendField = (FieldInput) -> Unit
private typealias FieldClock = () -> OffsetDateTime

private fun factory(value: OffsetDateTime?): String =
    value
        ?.withOffsetSameInstant(ZoneOffset.ofHours(8))
        ?.toLocalDateTime()
        ?.toString()
        ?.replace('T', ' ') ?: "—"

private fun localTime(value: String) =
    runCatching {
        java.time.LocalDateTime
            .parse(value.trim().replace(' ', 'T'))
            .atOffset(ZoneOffset.ofHours(8))
    }.getOrNull()

@Composable
private fun Input(
    label: String,
    text: String,
    change: (String) -> Unit,
) {
    OutlinedTextField(text, change, Modifier.fillMaxWidth(), label = { FieldText(label) })
}

@Composable
private fun Photos(
    d: FieldDraft,
    slot: String,
) {
    val values = d.photos[slot].orEmpty()
    FieldButton("拍摄水印照片 · 已存 ${values.size} 张", enabled = d.code.isNotBlank() || d.id.isNotBlank()) {
        d.capture = slot
    }
    values.forEachIndexed { index, photo ->
        FieldButton("核对第 " + (index + 1) + " 张照片") { d.preview = photo }
    }
    if (values.isNotEmpty()) FieldButton("移除最后一张") { d.photos = d.photos + (slot to values.dropLast(1)) }
}

@Composable
private fun Tag(d: FieldDraft) {
    if (d.uid == null) ReadTag { d.uid = it } else FieldButton("已读取标签 · 重新读取") { d.uid = null }
}

@Composable
private fun RunForm(
    run: FieldRun?,
    d: FieldDraft,
    now: FieldClock,
    lookup: (String) -> Unit,
    send: SendField,
) {
    FieldText("实物启停", strong = true)
    if (run == null) {
        FieldButton("扫描实物码") { d.scan = true }
        Input("实物编码", d.code) {
            d.code = it
            d.location = false
        }
        FieldButton("读取当前状态", enabled = !d.location && d.code.isNotBlank()) { lookup(d.code) }
        return
    }
    val runtime = run.runtime ?: return
    FieldText("${run.code} · ${run.name} · " + if (runtime.running) "运行中" else "未运行", strong = true)
    FieldText("近 24 小时运行 ${runtime.runHours} 小时，累计 ${runtime.cumulativeHours} 小时")
    if (runtime.needsReview) FieldText("存在断点，须核对启停原件后补录。", warning = true)
    runtime.segments.forEach {
        FieldText(factory(it.start) + " 至 " + if (it.conflict == null) factory(it.stop) else "连续启动冲突 " + factory(it.conflict))
        if (it.conflict != null) FieldText("冲突原件 " + it.startId + " 与 " + it.conflictId, warning = true)
    }
    run.recent.orEmpty().forEach {
        FieldText(
            factory(it.occurredAt) + (if (it.eventType.value == "START") " 启动" else " 停止") +
                if (it.voided) " · 已作废 " + it.voidReason.orEmpty() else "",
        )
    }
    runtime.availableActions.forEach { action ->
        if (action.code == "start" || action.code == "stop") {
            FieldButton(action.name.orEmpty()) {
                d.selection = action.code.orEmpty()
                d.confirmed = false
                d.text = ""
            }
        }
    }
    if (d.selection.isBlank()) return
    val start = d.selection == "start"
    val conflict = start && runtime.running && !runtime.needsReview
    Input("实际发生时间（工厂时间，留空为当前）", d.values["at"].orEmpty()) {
        d.values = mapOf("at" to it)
        d.confirmed = false
    }
    if (conflict) {
        FieldText("已有启动记录。请核对上次实际停止时间，系统将补记停止。", warning = true)
        Input("上次停止时间 YYYY-MM-DD HH:mm", d.text) {
            d.text = it
            d.confirmed = false
        }
        FieldButton(if (d.confirmed) "已确认上次停止" else "确认补记上次停止") { d.confirmed = !d.confirmed }
    }
    val at = d.values["at"].orEmpty()
    val inferred = if (conflict) localTime(d.text) else null
    FieldButton(
        if (start) "登记本机启动" else "登记本机停止",
        main = true,
        enabled = (at.isBlank() || localTime(at) != null) && (!conflict || (d.confirmed && inferred != null)),
    ) {
        val input =
            RunEventCreate(
                runtime.equipmentId,
                runtime.equipmentVersion,
                if (start) RunEventCreate.EventType.START else RunEventCreate.EventType.STOP,
                localTime(at) ?: now(),
                confirmed = conflict && d.confirmed,
                inferredStopAt = inferred,
            )
        send(fieldInput("run", runtime.equipmentId.toString(), input, RUN_RECORD))
    }
}

@Composable
private fun SwitchForm(
    tasks: List<SwitchTask>,
    d: FieldDraft,
    now: FieldClock,
    send: SendField,
) {
    if (tasks.isEmpty()) FieldText("当前窗口没有可见的切换任务")
    tasks.forEach { row ->
        FieldText(row.name.orEmpty() + " · " + factory(row.windowStart) + " 至 " + factory(row.windowEnd), strong = true)
        val machines = row.machines.orEmpty()
        row.receipt?.let { receipt ->
            FieldText("切出 " + machines.find { it.equipmentId == receipt.outgoing }?.equipCode + " · 运行 → 备用")
            FieldText("切入 " + machines.find { it.equipmentId == receipt.incoming }?.equipCode + " · 备用 → 运行")
            FieldText("发生 " + factory(receipt.occurredAt) + " · 接收 " + factory(receipt.receivedAt) + " · 操作人 " + receipt.personId)
            when (receipt.timing) {
                "LATE" -> FieldText("超时完成", warning = true)
                "DELAYED_UPLOAD" -> FieldText("现场窗内完成，迟到上传")
                else -> Unit
            }
        }
        if ("complete" !in row.availableActions.orEmpty() || row.id == null || row.version == null) {
            if (row.receipt == null) FieldText("暂无可办动作，请核对窗口、当前装机状态和启停原件。")
            return@forEach
        }
        FieldButton("选择现场实物") { d.switchTo(row.id.toString()) }
        if (row.id.toString() == d.id) {
            machines.forEach { machine ->
                FieldText("${machine.equipCode} · ${machine.tagNo} · ${machine.name} · ${machine.useStatus}")
                FieldButton(if (machine.equipmentId == d.outgoing) "已选切出" else "切出此机") {
                    d.outgoing = machine.equipmentId
                    d.confirmed = false
                }
                FieldButton(if (machine.equipmentId == d.incoming) "已选切入" else "切入此机") {
                    d.incoming = machine.equipmentId
                    d.confirmed = false
                }
            }
            val out = machines.singleOrNull { it.equipmentId == d.outgoing }
            val into = machines.singleOrNull { it.equipmentId == d.incoming }
            if (row.nfcRequired == true) {
                FieldText("原打卡点 " + row.checkpoint)
                Tag(d)
            }
            if (out != null && into != null && d.outgoing != d.incoming) {
                FieldButton(if (d.confirmed) "已核实两机现状" else "确认 ${out.equipCode} 正在运行、${into.equipCode} 处于备用") {
                    d.confirmed = !d.confirmed
                }
                FieldButton("确认现场切出停止、切入启动", main = true, enabled = d.confirmed && (row.nfcRequired != true || d.uid != null)) {
                    val command =
                        SwitchCommand(
                            checkNotNull(row.version),
                            checkNotNull(out.equipmentId),
                            checkNotNull(into.equipmentId),
                            checkNotNull(out.version),
                            checkNotNull(into.version),
                            checkNotNull(out.useStatus),
                            checkNotNull(into.useStatus),
                            "STANDBY",
                            "RUNNING",
                            now(),
                            row.taskPointId,
                            d.uid,
                        )
                    send(fieldInput("switch", d.id, command, InspectionAccess.EXECUTE))
                }
            }
        }
    }
}

@Composable
private fun SpecialForm(
    desk: InspectionDesk?,
    d: FieldDraft,
    now: FieldClock,
    send: SendField,
) {
    if (desk?.tasks.isNullOrEmpty()) FieldText("当前单位没有专项任务")
    desk?.tasks.orEmpty().forEach { task ->
        FieldText("${task.name} · ${task.orgName} · 截止 " + factory(task.dueAt), strong = true)
        task.items.orEmpty().forEachIndexed { index, line ->
            val seq = index + 1
            val record = task.results.orEmpty().firstOrNull { it.seq == seq }
            FieldText("$seq. $line")
            if (record != null) {
                FieldText("${record.result} · ${record.note.orEmpty()} · ${factory(record.occurredAt)}")
            } else if ("record" in task.availableActions.orEmpty()) {
                FieldButton("逐项检查") {
                    d.switchTo(task.id.toString())
                    d.seq = seq
                }
                if (d.id == task.id.toString() && d.seq == seq) {
                    if (task.checkpoint != null) {
                        FieldText("打卡点 " + task.checkpoint)
                        Tag(d)
                    }
                    if (task.checkpoint == null || d.uid != null) {
                        listOf("OK" to "正常", "NA" to "不适用", "ISSUE" to "发现问题").forEach { (key, label) ->
                            FieldButton(label, main = d.selection == key) { d.selection = key }
                        }
                        val issue = d.selection == "ISSUE"
                        FieldButton("扫描实物") { d.scan = true }
                        Input("设备编码（年度自检必填）", d.code) {
                            d.code = it
                            d.location = false
                        }
                        if (issue) {
                            listOf("WARN" to "预警", "ALARM" to "报警", "URGENT" to "紧急").forEach { (key, label) ->
                                FieldButton(label, main = d.level == key) { d.level = key }
                            }
                        }
                        Input("现场说明", d.text) { d.text = it }
                        Photos(d, "special")
                        FieldButton(
                            "保存检查结果",
                            enabled =
                                d.selection.isNotBlank() && (task.checkpoint == null || d.uid != null) &&
                                    (!issue || (d.code.isNotBlank() && !d.location && d.text.isNotBlank() && d.level != null)),
                        ) {
                            val input =
                                SpecialInput(
                                    checkNotNull(task.version),
                                    seq,
                                    d.selection,
                                    now(),
                                    d.attachments("special"),
                                    d.text,
                                    d.code.takeIf { it.isNotBlank() && !d.location },
                                    d.uid,
                                    if (issue) SpecialInput.Severity.valueOf(checkNotNull(d.level)) else null,
                                )
                            send(fieldInput("special", d.id, input, InspectionAccess.EXECUTE, d.photos["special"].orEmpty()))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CareForm(
    desk: InspectionDesk?,
    d: FieldDraft,
    now: FieldClock,
    send: SendField,
) {
    if (desk?.units.isNullOrEmpty()) FieldText("当前没有分派的特护机组")
    desk?.units.orEmpty().forEach { unit ->
        FieldText("${unit.equipment?.equipCode} · ${unit.equipment?.name}", strong = true)
        unit.history.orEmpty().firstOrNull()?.let { last ->
            FieldText("上次记录 " + factory(last.occurredAt))
            last.readings.orEmpty().forEach { row ->
                FieldText(
                    "${row.original?.item?.name} ${row.reading?.pointCode.orEmpty()} · " +
                        "${row.reading?.value.orEmpty()} ${row.original?.item?.unitCode.orEmpty()}",
                )
            }
        }
        unit.availableActions.orEmpty().filter { it == "CARE" || it == "CARE_JOINT" }.forEach { action ->
            FieldButton(if (action == "CARE") "操作记录" else "联合检查") {
                d.switchTo(unit.id.toString())
                d.layer = action
                d.code = unit.equipment?.equipCode.orEmpty()
            }
        }
        if (d.id != unit.id.toString() || d.layer.isEmpty()) return@forEach
        val values = mutableListOf<CareValue>()
        var complete = true
        for (original in unit.items.orEmpty()) {
            val item = original.item ?: continue
            if (item.layer.value != d.layer) continue
            val points = item.points.map { it.code to it.name }.ifEmpty { listOf("" to "") }
            for ((point, name) in points) {
                val key = "${original.id}/$point"
                val title = "${item.name} $name · ${item.refTag.orEmpty()} ${item.unitCode.orEmpty()}"
                val text = d.values[key].orEmpty()
                when (item.itemType.value) {
                    "OBSERVE" -> {
                        FieldText(title)
                        FieldButton("正常", main = text == "NORMAL") { d.values = d.values + (key to "NORMAL") }
                        unit.options
                            ?.phenomena
                            .orEmpty()
                            .filter { opt ->
                                item.phenomena.isEmpty() || item.phenomena.any { it.code == opt.code }
                            }.forEach { opt ->
                                FieldButton(
                                    opt.name.orEmpty(),
                                    main = text == opt.code,
                                ) { d.values = d.values + (key to checkNotNull(opt.code)) }
                            }
                    }

                    "PHOTO" -> {
                        FieldText(title)
                    }

                    else -> {
                        Input(title, text) { d.values = d.values + (key to it) }
                    }
                }
                if (item.photoRule.value != "NEVER" || item.itemType.value == "PHOTO") Photos(d, key)
                if (if (item.itemType.value == "PHOTO") d.photos[key].isNullOrEmpty() else text.isBlank()) complete = false
                values.add(
                    CareValue(
                        checkNotNull(original.id),
                        checkNotNull(original.version),
                        d.attachments(key),
                        point.ifEmpty {
                            null
                        },
                        text.ifEmpty { null },
                    ),
                )
            }
        }
        FieldButton("保存 ${values.size} 项原值", main = true, enabled = values.isNotEmpty() && complete) {
            val body =
                CareInput(
                    checkNotNull(unit.version),
                    checkNotNull(unit.equipment?.version),
                    CareInput.Layer.valueOf(d.layer),
                    now(),
                    values,
                )
            send(fieldInput("care", d.id, body, CARE_RECORD, d.photos.values.flatten()))
        }
    }
}

@Composable
private fun HazardChoices(
    desk: HazardDesk?,
    d: FieldDraft,
    verify: Boolean,
) {
    if (!desk?.categories.isNullOrEmpty()) FieldText("隐患类别")
    desk?.categories.orEmpty().forEach { entry ->
        FieldButton(entry.name.orEmpty(), main = d.category == entry.code) { d.category = entry.code }
    }
    if (!desk?.levels.isNullOrEmpty()) FieldText(if (verify) "核实等级" else "建议等级（选填）")
    desk?.levels.orEmpty().forEach { entry ->
        FieldButton(entry.name.orEmpty(), main = d.level == entry.code) { d.level = entry.code }
    }
}

@Composable
private fun PinField(
    value: String,
    update: (String) -> Unit,
) {
    OutlinedTextField(
        value,
        update,
        Modifier.fillMaxWidth(),
        singleLine = true,
        visualTransformation =
            androidx.compose.ui.text.input
                .PasswordVisualTransformation(),
        label = { FieldText("本人 PIN · 仅本次核验，不保存") },
    )
}

@Composable
private fun HazardForm(
    desk: HazardDesk?,
    own: Pair<UUID, UUID>?,
    d: FieldDraft,
    mine: Boolean,
    offline: Boolean,
    now: FieldClock,
    send: SendField,
    post: (FieldInput, String?) -> Unit,
    history: HazardHistory?,
    behaviors: List<HazardChoice>,
    readHistory: (UUID) -> Unit,
    viewPhoto: (UUID, UUID) -> Unit,
) {
    if (mine && d.action.isEmpty() && (offline || "report" in desk?.availableActions.orEmpty())) {
        FieldText(if (offline) "随手拍 · 仅本人本机暂存" else "隐患初报", strong = true)
        if (d.original == null && d.photos["hazard"].isNullOrEmpty()) {
            FieldButton("扫描设备或位置") { d.scan = true }
            FieldButton("实物", main = !d.location) {
                d.location = false
                d.code = ""
            }
            FieldButton("位置", main = d.location) {
                d.location = true
                d.code = ""
            }
            Input(if (d.location) "位置编码" else "实物编码", d.code) { d.code = it }
        } else {
            FieldText((if (d.location) "位置 " else "设备 ") + d.code)
            d.occurred?.let { FieldText("原采集时间 " + factory(it)) }
        }
        Photos(d, "hazard")
        Input("描述现场情况", d.text) { d.text = it }
        HazardChoices(desk, d, false)
        FieldButton(
            if (offline) "保存采集稿" else "确认对象和照片并上报",
            main = true,
            enabled = d.text.isNotBlank() && d.code.isNotBlank() && !d.photos["hazard"].isNullOrEmpty(),
        ) {
            val body = HazardReport(d.hazardPhotos(), d.code.trim(), d.location, d.text, d.category, d.level, d.occurred ?: now())
            val entry = fieldInput("hazard", d.code.trim(), body, HAZARD_REPORT, d.photos["hazard"].orEmpty())
            send(entry.copy(draftKey = d.original?.toString()))
        }
    }
    if (offline) return
    if (desk?.reports.isNullOrEmpty()) FieldText("当前没有可见原件")
    desk?.reports.orEmpty().forEach { row ->
        val status =
            when (row.status) {
                "DRAFT" -> if (row.photoIds.isNullOrEmpty()) "待补照片" else "待分派核实人"
                "PENDING_VERIFY" -> "待核实"
                "NOT_HAZARD" -> "不属隐患"
                "DUPLICATE" -> "重复上报"
                "PENDING_MAJOR_CONFIRM" -> "待重大确认"
                "PENDING_RECTIFY" -> "待整改"
                "PENDING_PLAN" -> "待提交治理方案"
                "PLAN_APPROVAL" -> "治理方案审批中"
                "RECTIFYING" -> "整改中"
                "PENDING_ACCEPT" -> "待验收"
                "PENDING_EVALUATION" -> "待上级评估"
                "CLOSED" -> "已销号"
                else -> row.status.orEmpty()
            }
        FieldText(row.no.orEmpty() + " · " + status, strong = true)
        FieldText(row.description.orEmpty())
        FieldText("发现 " + factory(row.foundAt) + " · 接收 " + factory(row.receivedAt))
        FieldText("原照片 " + row.photoIds.orEmpty().size + " 张 · " + (row.levelCode ?: row.suggestedLevel ?: "等级未定"))
        row.reason?.let { FieldText("核实意见 " + it) }
        row.measures?.let { FieldText("措施 " + it + " · 截止 " + factory(row.dueAt)) }
        val id = row.id?.toString() ?: return@forEach
        val version = row.version ?: return@forEach
        val subject = UUID.fromString(id)
        val loaded = history?.takeIf { it.original?.id == subject && it.original?.version == version }
        if (!mine) {
            FieldButton("核对本轮记录与前后照片") { readHistory(subject) }
            loaded?.let { evidence ->
                if (evidence.supervised == true) FieldText("重大隐患 · 挂牌督办", strong = true)
                evidence.temporaryAt?.let { FieldText("临时措施落实 " + factory(it)) }
                evidence.history.orEmpty().forEach { step ->
                    if (!step.note.isNullOrBlank()) FieldText(factory(step.at) + " · " + step.note)
                }
                row.photoIds.orEmpty().forEachIndexed { i, file ->
                    FieldButton("整改前 " + (i + 1)) { viewPhoto(subject, file) }
                }
                evidence.after.orEmpty().forEachIndexed { i, file ->
                    FieldButton("整改后 " + (i + 1)) { viewPhoto(subject, file) }
                }
            }
        }
        val actions =
            mapOf(
                "report" to "补证上报",
                "verify" to "核实隐患",
                "reject-not-hazard" to "不属隐患",
                "mark-duplicate" to "重复上报",
                "record-temp-measures" to "登记临时措施",
                "complete" to "完成整改",
                "add-photos" to "补充整改照片",
                "accept" to "签名验收",
                "accept-fail" to "退回整改",
            )
        for (key in row.availableActions.orEmpty()) {
            if (mine && key != "report") continue
            val label = actions[key] ?: continue
            FieldButton(label) {
                d.switchTo(id)
                d.action = key
            }
        }
        if (d.id != id || d.action !in row.availableActions.orEmpty()) return@forEach
        if (d.action in governanceActions) {
            val needsPhoto = d.action in setOf("complete", "add-photos")
            val signing = d.action == "accept"
            var pin by remember(id, d.action) { mutableStateOf("") }
            Input(if (d.action == "accept-fail") "退回原因与要求" else "办理说明", d.text) { d.text = it }
            if (needsPhoto) Photos(d, "hazard")
            if (signing) {
                if (loaded == null) FieldText("请先读取本轮记录，核对整改前后照片。")
                PinField(pin) { pin = it }
            }
            FieldButton(
                "确认" + actions[d.action],
                main = true,
                enabled =
                    d.text.isNotBlank() && (!needsPhoto || d.hazardPhotos().isNotEmpty()) &&
                        (!signing || (pin.isNotBlank() && !loaded?.after.isNullOrEmpty())),
            ) {
                val body = HazardFieldInput(version, d.hazardPhotos(), note = d.text)
                val credential = pin.takeIf { signing }
                pin = ""
                post(fieldInput(d.action, id, body, HAZARD_VIEW, d.photos["hazard"].orEmpty()), credential)
            }
            return@forEach
        }
        val body =
            when (d.action) {
                "report" -> {
                    Photos(d, "hazard")
                    if (row.photoIds.isNullOrEmpty() && d.photos["hazard"].isNullOrEmpty()) return@forEach
                    HazardDecision(version, d.hazardPhotos())
                }

                "reject-not-hazard" -> {
                    Input("不属于隐患的原因", d.text) { d.text = it }
                    if (d.text.isBlank()) return@forEach
                    HazardDecision(version, emptyList(), reason = d.text)
                }

                "mark-duplicate" -> {
                    FieldText("选择已核对的原单")
                    val choices = desk?.reports.orEmpty().filter { it.id != row.id && it.id != null }
                    for (candidate in choices) {
                        FieldButton(candidate.no.orEmpty(), main = d.selection == candidate.id.toString()) {
                            d.selection =
                                candidate.id.toString()
                        }
                    }
                    val original = choices.singleOrNull { it.id.toString() == d.selection }?.id ?: return@forEach
                    HazardDecision(version, emptyList(), duplicateOf = original)
                }

                "verify" -> {
                    HazardChoices(desk, d, true)
                    if (d.category == "BEHAVIOR") {
                        FieldText("涉及人员和行为 · 外来人员核实后按规则计分")
                        d.involved.forEach { participant ->
                            val name = behaviors.firstOrNull { it.code == participant.behavior }?.name.orEmpty()
                            FieldText((participant.company?.toString() ?: "本厂") + " · " + participant.person + " · " + name)
                            FieldButton("移除此人本次行为") { d.involved = d.involved - participant }
                        }
                        val worker = d.values["worker"].orEmpty()
                        val company = d.values["company"].orEmpty()
                        Input("涉及人员编号", worker) { d.values = d.values + ("worker" to it.trim()) }
                        Input("外来单位编号（本厂留空）", company) { d.values = d.values + ("company" to it.trim()) }
                        if (worker.isNotEmpty() || company.isNotEmpty()) {
                            val personId = runCatching { UUID.fromString(worker) }.getOrNull()
                            val companyId = runCatching { UUID.fromString(company) }.getOrNull()
                            FieldButton("取消本次添加") { d.values = d.values - "worker" - "company" }
                            if (personId != null && (company.isEmpty() || companyId != null)) {
                                behaviors.forEach option@{ kind ->
                                    val code = kind.code ?: return@option
                                    FieldButton(
                                        "添加 · " + kind.name.orEmpty(),
                                        enabled =
                                            d.involved.none {
                                                it.person == personId &&
                                                    it.behavior == code
                                            },
                                    ) {
                                        d.involved = d.involved + Participant(personId, code, companyId)
                                        d.values = d.values - "worker" - "company"
                                    }
                                }
                            } else {
                                FieldText("请核对完整编号，填写后选择行为。")
                            }
                            return@forEach
                        }
                    } else if (d.involved.isNotEmpty()) {
                        FieldText("已登记行为，请先切回作业行为核对。")
                        return@forEach
                    }
                    Input("整改措施", d.text) { d.text = it }
                    Input("整改期限（工厂时间，例如 2027-01-08 14:30）", d.values["due"].orEmpty()) { d.values = d.values + ("due" to it) }
                    FieldButton("临时措施", main = d.selection == "temporary") { d.selection = "temporary" }
                    FieldButton("非临时措施", main = d.selection == "regular") { d.selection = "regular" }
                    FieldText("指定其他责任人请在网页核实。")
                    if (own == null) return@forEach
                    FieldButton("指定本人和所在单位负责", main = d.confirmed) { d.confirmed = !d.confirmed }
                    val due = localTime(d.values["due"].orEmpty()) ?: return@forEach
                    if (!d.confirmed || d.selection.isEmpty() || d.category == null || d.level == null || d.text.isBlank()) return@forEach
                    HazardDecision(
                        version,
                        emptyList(),
                        categoryCode = d.category,
                        levelCode = d.level,
                        respOrgId = own.first,
                        respPersonId = own.second,
                        dueAt = due,
                        measures = d.text,
                        temporary = d.selection == "temporary",
                        participants = d.involved.takeIf { d.category == "BEHAVIOR" },
                    )
                }

                else -> {
                    return@forEach
                }
            }
        FieldButton("确认" + actions[d.action], main = true) {
            val right = if (d.action == "report") HAZARD_REPORT else HAZARD_VIEW
            send(fieldInput(d.action, id, body, right, d.photos["hazard"].orEmpty()))
        }
    }
}

@Composable
private fun LubeForm(
    window: LubeWindow?,
    d: FieldDraft,
    now: FieldClock,
    offline: Boolean,
    send: SendField,
    delay: (PmDeferral) -> Unit,
) {
    val rows = window?.items.orEmpty()
    if (rows.isEmpty()) FieldText("当前没有润滑任务")
    if (offline) FieldText("联网后请在本机回执中续传。服务端确认前任务仍待执行。")
    for (row in rows) {
        val id = row.id ?: continue
        val operation =
            when (row.type) {
                "LUBE_CHANGE" -> "换油"
                "LUBE_REFILL" -> "补油"
                else -> continue
            }
        FieldButton("$operation · ${row.equipment} · ${row.point} · ${row.due}") {
            d.switchTo(id.toString())
            d.selection = row.quantity?.toPlainString().orEmpty()
        }
        if (d.id != id.toString()) continue
        FieldText("原到期 ${row.originalDate} · 本次到期 ${row.due}")
        FieldText("${row.grade} · 标准量 ${row.quantity} ${row.unit}", strong = true)
        val actions = row.availableActions.orEmpty()
        if (!offline && "defer" in actions) {
            FieldButton(if (d.action == "defer") "返回执行" else "申请换油延期") {
                val next = if (d.action == "defer") "" else "defer"
                d.switchTo(id.toString())
                d.action = next
                d.selection = row.quantity?.toPlainString().orEmpty()
            }
        }
        if (d.action == "defer") {
            Input("申请日期（年-月-日）", d.code) { d.code = it }
            val until = runCatching { java.time.LocalDate.parse(d.code.trim()) }.getOrNull()
            for ((code, label) in listOf(
                "PRODUCTION" to "生产不允许停机",
                "SPARE" to "备件未到",
                "RESOURCE" to "人力不足",
                "CONDITION_OK" to "状态监测良好",
                "OTHER" to "其他",
            )) {
                FieldButton(label, main = d.category == code) { d.category = code }
            }
            Input("延期说明", d.text) { d.text = it }
            FieldButton("送审", enabled = until != null && d.category != null && d.text.isNotBlank(), main = true) {
                delay(PmDeferral(listOf(id), checkNotNull(d.category), d.text.trim(), "DEFER", checkNotNull(until)))
            }
            continue
        }
        if ("record" !in actions) continue
        if (d.uid == null) {
            FieldText("请读取该润滑点的 NFC 标签")
            ReadTag {
                d.uid = it
                d.occurred = now()
            }
        } else {
            FieldButton("已采集 · " + factory(d.occurred) + " · 重新读取") {
                d.uid = null
                d.occurred = null
            }
        }
        Input("实际$operation 量（${row.unit}）", d.selection) { d.selection = it }
        val quantity =
            d.selection
                .trim()
                .takeIf { Regex("[0-9]{1,12}([.][0-9]{1,4})?").matches(it) }
                ?.toBigDecimalOrNull()
        FieldButton("无异常", main = d.category == null) { d.category = null }
        for (code in window?.abnormalCodes.orEmpty()) {
            val label =
                when (code) {
                    "OIL_LOW" -> "油位低"
                    "OIL_LEAK" -> "漏油"
                    "OIL_DETERIORATED" -> "油质劣化"
                    "WRONG_OIL" -> "油品不符"
                    else -> code
                }
            FieldButton(label, main = d.category == code) { d.category = code }
        }
        Input("现场说明", d.text) { d.text = it }
        Photos(d, "lube")
        val ready =
            !d.uid.isNullOrBlank() && d.occurred != null && quantity != null && quantity.signum() > 0 &&
                row.oilId != null && row.version != null
        FieldButton(if (offline) "保存本机待传记录" else "确认$operation 并回写", enabled = ready, main = true) {
            val photos = d.photos["lube"].orEmpty()
            val input =
                LubeInput(
                    opId = UUID.randomUUID(),
                    version = checkNotNull(row.version),
                    oilId = checkNotNull(row.oilId),
                    quantity = checkNotNull(quantity),
                    nfc = checkNotNull(d.uid),
                    capturedAt = checkNotNull(d.occurred),
                    abnormal = d.category,
                    note = d.text.trim().ifEmpty { null },
                    photos = photos.map { UUID.fromString(it.fileId) },
                )
            send(fieldInput("lube", d.id, input, LUBE_EXECUTE, photos))
        }
    }
}

@Composable
private fun ComplianceForm(
    window: FieldWindow?,
    d: FieldDraft,
    now: FieldClock,
    offline: Boolean,
    send: SendField,
) {
    val rows = window?.tasks.orEmpty()
    if (rows.isEmpty()) FieldText("当前没有可办理的自做检验")
    if (offline) FieldText("仅存本机。请由本人联网续传，未确认前不作为合格依据。")
    for (row in rows) {
        val id = row.id ?: continue
        val item = row.definition ?: continue
        val code = row.code ?: continue
        val version = row.version ?: continue
        if (row.availableActions.orEmpty().isEmpty()) continue
        FieldButton("$code · ${row.name} · ${item.subType} · ${row.due}") { d.switchTo(id.toString()) }
        if (d.id != id.toString()) continue
        FieldText(item.basis)
        if (row.blocked == true) FieldText("该项目已触发使用限制", strong = true)
        FieldButton("扫描实物标签") { d.scan = true }
        if (d.code.isNotEmpty()) FieldText(if (!d.location && d.code == code) "已核对实物 $code" else "标签与本任务不符")
        Input("检查项与实测结果", d.text) { d.text = it }
        FieldButton("符合", main = d.category == "PASS") { d.category = "PASS" }
        FieldButton("发现问题", main = d.category == "FAIL") { d.category = "FAIL" }
        val ready = !d.location && d.code == code && d.category != null && d.text.isNotBlank() && d.text.length <= LOCATION_NOTE_LIMIT
        FieldButton(if (offline) "保留原件" else "提交本项记录", enabled = ready, main = true) {
            val input =
                FieldReading(
                    operation = UUID.randomUUID(),
                    actor = checkNotNull(window?.actor),
                    device = checkNotNull(window?.device),
                    code = code,
                    observed = now(),
                    result = checkNotNull(d.category),
                    observation = d.text.trim(),
                    version = version,
                )
            send(fieldInput("compliance", id.toString(), input, COMPLIANCE_EXECUTE))
        }
    }
}

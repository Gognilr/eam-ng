package com.plant.eam.app.feature.inspection.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.plant.eam.app.EamApplication
import com.plant.eam.app.device.WatermarkLocation
import com.plant.eam.app.feature.inspection.data.ANOMALY_VIEW
import com.plant.eam.app.feature.inspection.data.BIND
import com.plant.eam.app.feature.inspection.data.CHECK_IN
import com.plant.eam.app.feature.inspection.data.CheckpointPage
import com.plant.eam.app.feature.inspection.data.DAMAGE
import com.plant.eam.app.feature.inspection.data.FINISH
import com.plant.eam.app.feature.inspection.data.FieldCapture
import com.plant.eam.app.feature.inspection.data.FieldRow
import com.plant.eam.app.feature.inspection.data.InspectionChanged
import com.plant.eam.app.feature.inspection.data.InspectionEntry
import com.plant.eam.app.feature.inspection.data.InspectionPacket
import com.plant.eam.app.feature.inspection.data.InspectionRepository
import com.plant.eam.app.feature.inspection.data.InspectionStore
import com.plant.eam.app.feature.inspection.data.InspectionTicket
import com.plant.eam.app.feature.inspection.data.LocalReading
import com.plant.eam.app.feature.inspection.data.RouteSheet
import com.plant.eam.app.feature.inspection.data.RouteStop
import com.plant.eam.app.feature.inspection.data.START
import com.plant.eam.app.feature.inspection.data.SUBMIT
import com.plant.eam.app.feature.inspection.data.anomalyPermission
import com.plant.eam.app.feature.inspection.data.description
import com.plant.eam.app.feature.inspection.data.openFindings
import com.plant.eam.app.feature.inspection.data.sheet
import com.plant.eam.app.feature.verify.data.PlateMeta
import com.plant.eam.app.feature.verify.data.PlateShot
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.feature.verify.data.verificationSnapshot
import com.plant.eam.app.generated.model.CheckpointView
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.security.TerminalMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

internal sealed interface FieldPage {
    data object Busy : FieldPage

    class Notice(
        val text: String,
    ) : FieldPage

    class Admin(
        val list: CheckpointPage,
        val message: String? = null,
    ) : FieldPage

    class Home(
        val sheets: List<RouteSheet>,
        val entries: List<InspectionEntry>,
        val drafts: List<LocalReading>,
        val message: String?,
    ) : FieldPage

    class Route(
        val sheet: RouteSheet,
        val local: Boolean,
        val drafts: List<LocalReading>,
        val last: InspectionEntry?,
        val message: String? = null,
    ) : FieldPage

    class Editor(
        val route: Route,
        val point: RouteStop,
        damage: Boolean,
        input: FieldCapture,
    ) : FieldPage {
        var damage by mutableStateOf(damage)
        var capture by mutableStateOf(input)
        var index by mutableStateOf(0)
        var warning by mutableStateOf<String?>(null)
    }

    class Camera(
        val editor: Editor,
        val row: FieldRow?,
        val place: WatermarkLocation.Inspection,
    ) : FieldPage

    class Preview(
        val editor: Editor,
        val jpeg: ByteArray,
    ) : FieldPage
}

internal class InspectionViewModel(
    private val app: EamApplication,
    val ticket: InspectionTicket,
    val admin: Boolean,
    private val scope: CoroutineScope,
) {
    private val foreground = AtomicBoolean()
    private val closed = AtomicBoolean()
    private val current = { active() && foreground.get() }
    private lateinit var store: InspectionStore
    private var repository: InspectionRepository? = null
    private var packets = emptyMap<String, InspectionPacket>()
    private var downloaded = emptyMap<String, RouteSheet>()
    private val latest = mutableMapOf<String, RouteSheet>()

    var page by mutableStateOf<FieldPage>(FieldPage.Busy)
        private set
    private var bindingTag: String? = null
    var tagReady by mutableStateOf(false)
        private set
    var person by mutableStateOf("")
        private set
    var connected by mutableStateOf(false)
        private set
    var runAllowed by mutableStateOf(false)
        private set

    fun active() = !closed.get() && app.inspectionTicket === ticket && ticket.valid()

    fun resume() = foreground.set(true)

    fun pause() {
        foreground.set(false)
        clearTag()
        if (page === FieldPage.Busy) close()
    }

    fun close() {
        closed.set(true)
        page = FieldPage.Busy
        person = ""
        clearTag()
        packets = emptyMap()
        downloaded = emptyMap()
    }

    fun clockTime(): Instant = Instant.ofEpochMilli(app.clock.millis())

    private fun load(block: () -> FieldPage) {
        if (!current()) return
        page = FieldPage.Busy
        scope.launch {
            val result =
                try {
                    withContext(Dispatchers.IO) {
                        check(current())
                        block()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (http: MobileHttpResponseException) {
                    if (!current()) return@launch
                    withContext(Dispatchers.IO) {
                        if (current() && http.statusCode in setOf(401, 403, 404, 409, 426)) {
                            runCatching { app.revokeInspection(ticket) }
                            if (ticket.valid()) app.handleHttpFailure(http)
                        }
                    }
                    FieldPage.Notice("未核实原件、版本或权限。请同步后核对原操作，勿重复办理。")
                } catch (_: InspectionChanged) {
                    withContext(Dispatchers.IO) {
                        if (current()) runCatching { app.revokeInspection(ticket) }
                    }
                    FieldPage.Notice("任务、实物或权限已变化，请重新同步")
                } catch (_: IOException) {
                    FieldPage.Notice("网络中断，结果未经确认。照片及已发起操作保留在本机，联网后核对原号。")
                } catch (_: Exception) {
                    FieldPage.Notice("无法核实资料、照片或原回执，请检查时间与权限并重新同步")
                }
            ensureActive()
            if (current()) page = result
        }
    }

    fun start() {
        load {
            store = app.inspectionStore(ticket, current)
            val snapshot = if (ticket.registration.mode == TerminalMode.SHARED) app.activeOfflineSnapshot() else null
            val epoch = snapshot?.verificationSnapshot(ticket.user, clockTime())
            if (ticket.epoch != null) check(ticket.epoch == epoch)
            val employee =
                snapshot
                    ?.credentials
                    ?.singleOrNull { it.userId == ticket.user }
                    ?.name
                    ?.takeIf { epoch != null && it.isNotBlank() }
            person = employee.orEmpty()
            runAllowed = false
            connected = false
            if (ticket.epoch == null) {
                val api = app.inspectionApi(ticket, current)
                repository = InspectionRepository(ticket, api, store, app.clock, current)
                try {
                    val identity = checkNotNull(repository).identity(admin)
                    person = employee ?: identity.first
                    runAllowed = identity.second
                    connected = true
                } catch (network: IOException) {
                    if (admin) throw network
                }
            }
            if (admin) {
                FieldPage.Admin(checkNotNull(repository).checkpoints("", 1))
            } else {
                check(ticket.execute)
                val materials = app.currentInspectionPackets().map { it.sheet() to it }
                downloaded = materials.associate { it.first.id to it.first }
                packets = materials.associate { it.first.id to it.second }
                home()
            }
        }
    }

    fun openHints(sheet: RouteSheet): List<String> =
        if (ANOMALY_VIEW in ticket.anomalyRights) {
            packets[sheet.id]?.openFindings(sheet).orEmpty().map { it.label }
        } else {
            emptyList()
        }

    private fun home(message: String? = null): FieldPage.Home {
        val sheets = downloaded.map { (id, frozen) -> latest[id] ?: frozen }.sortedBy { it.start }
        val entries = store.entries().filter { it.action != BIND && anomalyPermission(it.action) == null }
        val drafts = store.local().filter { it.task in packets }
        return FieldPage.Home(sheets, entries, drafts, message)
    }

    fun list() = load { home() }

    fun checkpoints(
        query: String,
        page: Int,
    ) {
        load { FieldPage.Admin(checkNotNull(repository).checkpoints(query, page)) }
    }

    fun readBinding(
        view: FieldPage.Admin,
        uid: String,
    ) {
        if (page !== view || !admin || !current()) return
        bindingTag = uid
        tagReady = true
    }

    fun clearTag() {
        bindingTag = null
        tagReady = false
    }

    fun bind(
        view: FieldPage.Admin,
        point: CheckpointView,
        pending: InspectionEntry?,
    ) {
        if (page !== view) return
        val now = clockTime()
        val uid = bindingTag
        clearTag()
        load {
            val repo = checkNotNull(repository)
            val entry = repo.bind(point, uid, pending, now)
            FieldPage.Admin(repo.checkpoints(view.list.query, view.list.page), entry.description())
        }
    }

    private fun routePage(
        sheet: RouteSheet,
        local: Boolean,
        notice: String? = null,
    ): FieldPage.Route {
        val drafts = store.local().filter { it.task == sheet.id }
        val last = store.entries().firstOrNull { it.entity == sheet.id && it.action != BIND }
        return FieldPage.Route(sheet, local, drafts, last, notice)
    }

    private fun RouteSheet.withLocalMaterials(frozen: RouteSheet): RouteSheet {
        val merged =
            stops.map { point ->
                val original = frozen.stops.single { it.seq == point.seq && it.point == point.point }
                if (point.machines.isEmpty() && !point.submitted && (point.tag != null || START in actions)) {
                    point.copy(machines = original.machines, tag = point.tag ?: original.tag)
                } else {
                    point
                }
            }
        return copy(stops = merged)
    }

    fun open(
        id: String,
        local: Boolean,
        begin: Boolean = false,
    ) {
        val now = clockTime()
        load {
            val packet = packets.getValue(id)
            if (local) {
                val frozen = downloaded.getValue(id)
                val fresh =
                    try {
                        repository?.open(packet) ?: latest[id]
                    } catch (_: IOException) {
                        latest[id]
                    }
                val localSheet = fresh?.withLocalMaterials(frozen) ?: frozen
                routePage(localSheet, true)
            } else {
                val fresh = checkNotNull(repository).open(packet)
                latest[id] = fresh
                val view = routePage(fresh, false)
                if (begin && START in fresh.actions && view.last?.pending != true) {
                    perform(view, START, 0, FieldCapture(), now)
                } else {
                    view
                }
            }
        }
    }

    fun recover(original: InspectionEntry) {
        if (ticket.epoch != null || page === FieldPage.Busy) return
        load {
            val result = checkNotNull(repository).recover(original)
            val packet = packets[result.entity]
            if (packet != null && packet.route != null) {
                val fresh = checkNotNull(repository).open(packet)
                latest[fresh.id] = fresh
                routePage(fresh, false, result.description())
            } else {
                home(result.description())
            }
        }
    }

    fun readTag(
        route: FieldPage.Route,
        uid: String,
    ) {
        if (page !== route || !current()) return
        val point = route.sheet.matchingTag(uid, route.local)
        if (point == null) {
            page = FieldPage.Route(route.sheet, route.local, route.drafts, route.last, "标签不属于本次可读点，未打卡")
            return
        }
        val at = clockTime()
        val capture = FieldCapture(tag = uid, scannedAt = at.toString())
        if (route.local) {
            edit(route, point, input = capture)
        } else {
            load { perform(route, CHECK_IN, point.seq, capture, at) }
        }
    }

    fun edit(
        route: FieldPage.Route,
        point: RouteStop,
        damage: Boolean = false,
        input: FieldCapture = FieldCapture(),
    ) {
        if (page !== route || !current() || point !in route.sheet.stops || point.submitted) return
        if (route.local && point.machines.isEmpty()) return
        val allowed =
            when {
                route.local && damage -> point.tag != null
                route.local -> point.canCollect(route.sheet.nfc, input)
                damage -> DAMAGE in point.actions
                else -> SUBMIT in point.actions
            }
        if (!allowed || (!route.local && route.last?.pending == true)) return
        page = FieldPage.Editor(route, point, damage, input)
    }

    fun task(
        route: FieldPage.Route,
        action: String,
    ) {
        if (page !== route || route.local || action !in listOf(START, FINISH)) return
        val at = clockTime()
        load { perform(route, action, 0, FieldCapture(), at) }
    }

    private fun perform(
        route: FieldPage.Route,
        action: String,
        seq: Int,
        capture: FieldCapture,
        at: Instant,
    ): FieldPage {
        check(!route.local && route.last?.pending != true)
        val repo = checkNotNull(repository)
        val packet = packets.getValue(route.sheet.id)
        val entry =
            try {
                repo.act(packet, route.sheet, action, seq, capture, at)
            } catch (network: IOException) {
                val op = store.entries().firstOrNull { it.entity == route.sheet.id && it.pending }
                if (op != null || seq == 0) throw network
                val local = route.sheet.withLocalMaterials(downloaded.getValue(route.sheet.id))
                val original = local.stops.single { it.seq == seq }
                val retained = if (action == DAMAGE) capture.copy(scannedAt = at.toString()) else capture
                store.collect(local, original, retained, at)
                return home("断网，已留本机采集稿。未办理，请联网后核对。")
            }
        val fresh = repo.open(packet)
        latest[fresh.id] = fresh
        val updated = routePage(fresh, false, entry.description())
        val point = fresh.stops.singleOrNull { it.seq == seq }
        if (entry.attempt.step == VerificationStep.APPLIED && !entry.notice.contains("时间存疑") &&
            action in setOf(CHECK_IN, DAMAGE) && point != null && SUBMIT in point.actions
        ) {
            return FieldPage.Editor(updated, point, false, FieldCapture())
        }
        return updated
    }

    fun save(
        editor: FieldPage.Editor,
        local: Boolean,
    ) {
        if (page !== editor || !current()) return
        val at = clockTime()
        val capture = editor.capture
        val point = editor.point
        val route = editor.route
        if (editor.damage && (capture.reason.isBlank() || capture.evidence.isEmpty())) {
            editor.warning = "请拍摄现场并说明标签异常"
            return
        }
        if (local || route.local) {
            if (editor.damage) {
                check(route.local)
                val evidence = capture.copy(scannedAt = at.toString())
                load {
                    store.collect(route.sheet, point, evidence, at)
                    editor.capture = evidence
                    editor.damage = false
                    editor.warning = "已留本机凭据，未向服务器打卡。完成采集后请保存。"
                    editor
                }
                return
            }
            load {
                store.collect(route.sheet, point, capture, at)
                val merged = route.sheet.withLocalMaterials(downloaded.getValue(route.sheet.id))
                routePage(merged, true, "已加密保存第 ${point.seq} 点采集稿，未提交，待核对")
            }
        } else {
            val action = if (editor.damage) DAMAGE else SUBMIT
            load { perform(route, action, point.seq, capture, at) }
        }
    }

    fun camera(
        editor: FieldPage.Editor,
        row: FieldRow?,
    ) {
        if (page !== editor || !current() || person.isBlank()) return
        val machine = editor.point.machines.singleOrNull { it.id == row?.machine }
        val evidence = downloaded[editor.route.sheet.id]?.stops?.singleOrNull { it.seq == editor.point.seq }
        val title =
            machine?.title ?: evidence
                ?.machines
                .orEmpty()
                .joinToString("、") { it.title }
                .ifBlank { "标签异常 · 待现场核对" }
        val location = if (editor.point.checkpoint == null) editor.route.sheet.source else editor.point.name
        page = FieldPage.Camera(editor, row, WatermarkLocation.Inspection(location, title))
    }

    fun captured(
        camera: FieldPage.Camera,
        at: Instant,
        jpeg: ByteArray,
    ) {
        if (page !== camera) return
        val shot = PlateShot.capture(at, jpeg)
        load {
            store.retain(shot)
            val editor = camera.editor
            val input = editor.capture
            val row = camera.row
            editor.capture =
                if (row == null) {
                    input.copy(evidence = input.evidence + shot.meta)
                } else {
                    val answer = input.answer(row)
                    input.record(row, answer.copy(photos = answer.photos + shot.meta))
                }
            editor
        }
    }

    fun preview(
        editor: FieldPage.Editor,
        meta: PlateMeta,
    ) {
        if (page === editor) load { FieldPage.Preview(editor, store.photo(meta)) }
    }

    fun back(exit: () -> Unit) {
        when (val view = page) {
            is FieldPage.Camera -> page = view.editor
            is FieldPage.Preview -> page = view.editor
            is FieldPage.Editor -> page = view.route
            is FieldPage.Route -> list()
            else -> exit()
        }
    }
}

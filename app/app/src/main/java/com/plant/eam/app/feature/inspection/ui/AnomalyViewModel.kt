package com.plant.eam.app.feature.inspection.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.plant.eam.app.EamApplication
import com.plant.eam.app.device.QrRoute
import com.plant.eam.app.feature.inspection.data.ANOMALY_HANDLE
import com.plant.eam.app.feature.inspection.data.ANOMALY_REPORT
import com.plant.eam.app.feature.inspection.data.ANOMALY_VIEW
import com.plant.eam.app.feature.inspection.data.InspectionChanged
import com.plant.eam.app.feature.inspection.data.InspectionEntry
import com.plant.eam.app.feature.inspection.data.InspectionRepository
import com.plant.eam.app.feature.inspection.data.InspectionTicket
import com.plant.eam.app.feature.inspection.data.LocalAnomaly
import com.plant.eam.app.feature.inspection.data.OpenFinding
import com.plant.eam.app.feature.inspection.data.anomalyPermission
import com.plant.eam.app.feature.inspection.data.fieldHandling
import com.plant.eam.app.feature.inspection.data.fieldReport
import com.plant.eam.app.feature.inspection.data.mobileHandling
import com.plant.eam.app.feature.inspection.data.openFindings
import com.plant.eam.app.feature.inspection.data.sheet
import com.plant.eam.app.feature.scan.data.assetRoute
import com.plant.eam.app.feature.verify.data.PlateMeta
import com.plant.eam.app.feature.verify.data.PlateShot
import com.plant.eam.app.feature.verify.data.verificationSnapshot
import com.plant.eam.app.generated.model.AnomalyDetail
import com.plant.eam.app.generated.model.AnomalyItem
import com.plant.eam.app.generated.model.AnomalyTarget
import com.plant.eam.app.generated.model.PageResultAnomalySummary
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.security.TerminalMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal sealed interface AnomalyPage {
    data object Busy : AnomalyPage

    class Home(
        val list: PageResultAnomalySummary?,
        val filter: String?,
        val hints: List<OpenFinding>,
        val drafts: List<LocalAnomaly>,
        val entries: List<InspectionEntry>,
        val offline: Boolean,
    ) : AnomalyPage

    class Detail(
        val data: AnomalyDetail,
    ) : AnomalyPage

    data class Editor(
        val level: String = "WARN",
        val local: Boolean = false,
        val code: String = "",
        val location: Boolean = false,
        val target: AnomalyTarget? = null,
        val item: AnomalyItem? = null,
        val point: String? = null,
        val phenomenon: String? = null,
        val description: String = "",
        val photos: List<PlateMeta> = emptyList(),
        val detail: AnomalyDetail? = null,
        val action: String? = null,
        val until: OffsetDateTime? = null,
    ) : AnomalyPage {
        override fun toString() = "巡检异常现场编辑"

        val document get() = detail?.anomaly?.docNo ?: target?.code ?: code.trim()
        val subject get() = detail?.anomaly?.targetLabel ?: target?.name ?: document
    }

    class Scan(
        val editor: Editor,
    ) : AnomalyPage

    class Camera(
        val editor: Editor,
    ) : AnomalyPage

    class Preview(
        val from: AnomalyPage,
        val bytes: ByteArray,
    ) : AnomalyPage

    class Receipt(
        val entry: InspectionEntry,
    ) : AnomalyPage

    class Notice(
        val message: String,
    ) : AnomalyPage
}

internal class AnomalyViewModel(
    private val app: EamApplication,
    val ticket: InspectionTicket,
    private val scope: CoroutineScope,
) {
    private val closed = AtomicBoolean()
    private val foreground = AtomicBoolean()
    private val current = { active() && foreground.get() }
    private val store by lazy { app.inspectionStore(ticket, current) }
    private val repository by lazy { InspectionRepository(ticket, app.inspectionApi(ticket, current), store, app.clock, current) }
    val report = ANOMALY_REPORT in ticket.anomalyRights
    val view = ANOMALY_VIEW in ticket.anomalyRights
    val handle = ANOMALY_HANDLE in ticket.anomalyRights && view && ticket.epoch == null
    var person by mutableStateOf("")
        private set
    var page by mutableStateOf<AnomalyPage>(AnomalyPage.Busy)
        private set
    var warning by mutableStateOf("")
        private set

    fun active() = !closed.get() && app.inspectionTicket === ticket && ticket.valid()

    fun visible(value: Boolean) = foreground.set(value)

    fun close() {
        closed.set(true)
        person = ""
        page = AnomalyPage.Busy
    }

    private fun load(block: () -> AnomalyPage) {
        if (!current()) return
        warning = ""
        page = AnomalyPage.Busy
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
                    AnomalyPage.Notice("对象、资料或权限无法确认。请核对编号并重新同步，已发起的操作请按原号核对。")
                } catch (_: InspectionChanged) {
                    withContext(Dispatchers.IO) { if (current()) runCatching { app.revokeInspection(ticket) } }
                    AnomalyPage.Notice("对象、版本或权限已变化，请重新同步核对")
                } catch (_: IOException) {
                    AnomalyPage.Notice("联网中断。提交结果未确认，请在本机回执中核对原号。紧急情况须同时电话通知。")
                } catch (_: Exception) {
                    AnomalyPage.Notice("请核对资料、时间、照片及本机未决操作。没有回执前请勿重复上报。")
                }
            if (active()) page = next
        }
    }

    private fun identify(right: String): Boolean {
        check(right in ticket.anomalyRights)
        val snapshot = if (ticket.registration.mode == TerminalMode.SHARED) app.activeOfflineSnapshot() else null
        val epoch = snapshot?.verificationSnapshot(ticket.user, app.clock.instant())
        if (ticket.epoch != null) check(epoch == ticket.epoch)
        val employee =
            snapshot
                ?.credentials
                ?.singleOrNull { it.userId == ticket.user }
                ?.name
                ?.takeIf { epoch != null && it.isNotBlank() }
        person = employee.orEmpty()
        if (ticket.epoch != null) return false
        return try {
            person = employee ?: repository.identity(false, right).first
            true
        } catch (_: IOException) {
            false
        }
    }

    fun home(
        filter: String? = null,
        number: Int = 1,
    ) {
        load {
            val online = identify(if (view) ANOMALY_VIEW else ANOMALY_REPORT)
            val entries =
                store.entries().filter {
                    val permission = anomalyPermission(it.action)
                    permission != null && permission in ticket.anomalyRights && (permission != ANOMALY_HANDLE || view)
                }
            val hints =
                if (view && ticket.execute) {
                    app.currentInspectionPackets().flatMap { it.openFindings(it.sheet()) }.distinctBy { it.id }
                } else {
                    emptyList()
                }
            val list =
                if (view && online) {
                    try {
                        repository.anomalyPage(number, filter).also { check(it.page == number.toLong()) }
                    } catch (_: IOException) {
                        null
                    }
                } else {
                    null
                }
            AnomalyPage.Home(
                list,
                filter,
                hints,
                if (report) store.anomalyDrafts() else emptyList(),
                entries,
                !online || (view && list == null),
            )
        }
    }

    fun open(id: UUID) {
        load {
            check(view && ticket.epoch == null)
            repository.identity(false, ANOMALY_VIEW)
            AnomalyPage.Detail(repository.anomalyDetail(id).also { check(it.anomaly?.id == id) })
        }
    }

    fun begin(
        urgent: Boolean,
        local: Boolean = false,
    ) {
        load {
            val connected = identify(ANOMALY_REPORT)
            AnomalyPage.Editor(if (urgent) "URGENT" else "WARN", local || !connected)
        }
    }

    fun act(
        detail: AnomalyPage.Detail,
        action: String,
    ) {
        if (!current() || page !== detail || !handle || action !in mobileHandling ||
            action !in detail.data.availableActions.orEmpty()
        ) {
            return
        }
        page = AnomalyPage.Editor(detail = detail.data, action = action)
    }

    fun edit(editor: AnomalyPage.Editor) {
        if (current() && page is AnomalyPage.Editor) {
            page = editor
            warning = ""
        }
    }

    fun resolve(editor: AnomalyPage.Editor) {
        if (page !== editor || editor.local || editor.target != null || editor.code.isBlank()) return
        load {
            repository.identity(false, ANOMALY_REPORT)
            val target =
                try {
                    repository.anomalyTarget(editor.code.trim(), editor.location)
                } catch (http: MobileHttpResponseException) {
                    if (http.statusCode != java.net.HttpURLConnection.HTTP_NOT_FOUND) throw http
                    warning = "未找到可上报对象，请核对设备编码或位号"
                    return@load editor
                }
            check(target.code == editor.code.trim() && (target.equipmentId == null) == editor.location)
            editor.copy(target = target)
        }
    }

    fun scan(editor: AnomalyPage.Editor) {
        if (current() && page === editor) page = AnomalyPage.Scan(editor)
    }

    fun scanned(
        scan: AnomalyPage.Scan,
        raw: String?,
    ) {
        if (!current() || page !== scan) return
        val editor = scan.editor
        val route = raw?.let(::assetRoute)
        page =
            when {
                route is QrRoute.Equipment -> {
                    editor.copy(code = route.code, location = false)
                }

                route is QrRoute.Location && editor.level == "URGENT" -> {
                    editor.copy(code = route.code, location = true)
                }

                else -> {
                    warning = "未取得可用设备码，紧急上报也可用位号"
                    editor
                }
            }
    }

    fun camera(editor: AnomalyPage.Editor) {
        if (current() && page === editor && person.isNotBlank() && editor.document.isNotBlank() && editor.subject.isNotBlank()) {
            page = AnomalyPage.Camera(editor)
        }
    }

    fun capture(
        camera: AnomalyPage.Camera,
        at: Instant,
        jpeg: ByteArray,
    ) {
        if (page !== camera) return
        load {
            val shot = PlateShot.capture(at, jpeg)
            store.retain(shot)
            camera.editor.copy(photos = camera.editor.photos + shot.meta)
        }
    }

    fun preview(photo: PlateMeta) {
        val from = page
        load { AnomalyPage.Preview(from, store.photo(photo)) }
    }

    fun thumbnail(
        detail: AnomalyPage.Detail,
        file: UUID,
    ) {
        if (page !== detail) return
        load {
            repository.identity(false, ANOMALY_VIEW)
            val image = repository.anomalyPhoto(checkNotNull(detail.data.anomaly?.id), file)
            check(image.mimeType?.startsWith("image/") == true)
            AnomalyPage.Preview(detail, Base64.getDecoder().decode(checkNotNull(image.base64)))
        }
    }

    fun submit(editor: AnomalyPage.Editor) {
        if (page !== editor) return
        val at = app.clock.instant()
        load {
            if (editor.local) {
                check(report && editor.detail == null)
                store.collectAnomaly(editor.code.trim(), editor.location, editor.level, editor.description, editor.photos, at)
                return@load AnomalyPage.Notice("仅保存本机采集稿，未上报、未通知。请联网后重新核实现场，紧急情况须电话通知。")
            }
            val input =
                if (editor.detail != null) {
                    fieldHandling(editor.detail, checkNotNull(editor.action), editor.description, editor.until, editor.photos)
                } else {
                    fieldReport(
                        checkNotNull(editor.target),
                        editor.level,
                        editor.item,
                        editor.point,
                        editor.phenomenon,
                        editor.description,
                        editor.photos,
                    )
                }
            AnomalyPage.Receipt(repository.submitAnomaly(input, at))
        }
    }

    fun recover(entry: InspectionEntry) {
        if (page is AnomalyPage.Busy) return
        load { AnomalyPage.Receipt(repository.recover(entry)) }
    }

    fun back(exit: () -> Unit) {
        warning = ""
        when (val view = page) {
            is AnomalyPage.Home, AnomalyPage.Busy -> exit()
            is AnomalyPage.Scan -> page = view.editor
            is AnomalyPage.Camera -> page = view.editor
            is AnomalyPage.Preview -> page = view.from
            is AnomalyPage.Editor -> if (view.detail != null) page = AnomalyPage.Detail(view.detail) else home()
            else -> home()
        }
    }
}

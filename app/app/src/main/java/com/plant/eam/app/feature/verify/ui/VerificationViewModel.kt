package com.plant.eam.app.feature.verify.ui

import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.plant.eam.app.EamApplication
import com.plant.eam.app.device.QrRoute
import com.plant.eam.app.device.WatermarkLocation
import com.plant.eam.app.feature.scan.data.assetRoute
import com.plant.eam.app.feature.verify.data.PlateShot
import com.plant.eam.app.feature.verify.data.VerificationAccess
import com.plant.eam.app.feature.verify.data.VerificationDetail
import com.plant.eam.app.feature.verify.data.VerificationForm
import com.plant.eam.app.feature.verify.data.VerificationRecord
import com.plant.eam.app.feature.verify.data.VerificationRepository
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.feature.verify.data.VerificationStore
import com.plant.eam.app.feature.verify.data.verificationSnapshot
import com.plant.eam.app.feature.verify.data.verifiedBody
import com.plant.eam.app.generated.model.VerificationMobileView.Result
import com.plant.eam.app.generated.model.VerificationModelChoice
import com.plant.eam.app.generated.model.VerificationProposal
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.app.sync.RetrofitMobileSyncGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private const val MIN_JPEG_MARKER_BYTES = 4

internal sealed interface VerificationPage {
    data object Loading : VerificationPage

    class Notice(
        val message: String,
    ) : VerificationPage

    class Home(
        val records: List<VerificationRecord>,
    ) : VerificationPage

    class Scan(
        val editor: Editor? = null,
    ) : VerificationPage

    class Camera(
        val editor: Editor,
        val location: WatermarkLocation.Qr,
    ) : VerificationPage

    class Editor(
        val form: VerificationForm,
    ) : VerificationPage {
        var result by mutableStateOf<Result?>(null)
        var name by mutableStateOf("")
        var serial by mutableStateOf("")
        var query by mutableStateOf("")
        var choices by mutableStateOf(emptyList<VerificationModelChoice>())
        var choice by mutableStateOf<VerificationModelChoice?>(null)
        var originalModel by mutableStateOf<VerificationModelChoice?>(null)
        var searching by mutableStateOf(false)
        var hint by mutableStateOf("")
        var use by mutableStateOf<String?>(null)
        var technical by mutableStateOf<String?>(null)
        var shots by mutableStateOf(emptyList<PlateShot>())
        var warning by mutableStateOf<String?>(null)

        fun changes(): VerificationProposal? {
            if (result != Result.MISMATCH && result != Result.EXTRA) return null
            val old = form.basis.original
            return VerificationProposal(
                name = name.trim().takeIf { it.isNotEmpty() && it != old?.name },
                modelId = choice?.id?.takeIf { it != old?.modelId },
                serialNo = serial.trim().takeIf { it.isNotEmpty() && it != old?.serialNo },
                useStatus = use?.takeIf { it != old?.useStatus },
                techStatus = technical?.takeIf { it != old?.techStatus },
            ).takeUnless { it == VerificationProposal() }
        }
    }

    class Detail(
        val value: VerificationDetail,
    ) : VerificationPage
}

internal class VerificationViewModel(
    private val app: EamApplication,
    private val session: ActiveMobileSession?,
    private val user: UUID,
    private val registration: TerminalRegistration,
    private val scope: CoroutineScope,
) {
    private val login = app.verificationGuard(session, user, registration)
    private val foreground = AtomicBoolean()
    private val closed = AtomicBoolean()
    private val current = { !closed.get() && foreground.get() && login() }
    private lateinit var store: VerificationStore
    private var repo: VerificationRepository? = null
    private var snapshot: String? = null

    val online = session != null
    var modelAccess by mutableStateOf(false)
        private set
    var person by mutableStateOf("")
        private set
    var page by mutableStateOf<VerificationPage>(VerificationPage.Loading)
        private set

    fun active(): Boolean = !closed.get() && login()

    fun resume() {
        foreground.set(true)
    }

    fun pause() {
        foreground.set(false)
        if (page == VerificationPage.Loading) close()
    }

    fun close() {
        closed.set(true)
        page = VerificationPage.Loading
        person = ""
    }

    private fun load(block: () -> VerificationPage) {
        if (!current()) return
        page = VerificationPage.Loading
        scope.launch {
            val next =
                try {
                    withContext(Dispatchers.IO) {
                        check(current())
                        block()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: MobileHttpResponseException) {
                    if (!current()) return@launch
                    withContext(Dispatchers.IO) {
                        if (current() && failure.statusCode in setOf(401, 403, 404, 409, 426) && ::store.isInitialized) {
                            runCatching { store.invalidate() }
                        }
                        if (current() && (failure.requiresReauthentication || failure.requiresRemoteWipe || failure.requiresUpgrade)) {
                            app.handleHttpFailure(failure)
                        }
                    }
                    VerificationPage.Notice(
                        when (failure.statusCode) {
                            401, 403 -> "当前登录或权限已失效，请重新登录"
                            404 -> "无法查看该对象或原件，请重新核实范围"
                            409 -> "原件、安装或版本已变化，请联系设备员核实"
                            426 -> "请升级后再核对"
                            else -> "服务未确认，请从本机记录核对原操作"
                        },
                    )
                } catch (_: IOException) {
                    VerificationPage.Notice("网络中断，未确认办理结果。请在联网后查看本机记录，勿重复建单。")
                } catch (_: Exception) {
                    VerificationPage.Notice("无法核实依据、照片或原回执。请核对原件和终端时间，勿重复办理。")
                }
            ensureActive()
            if (current()) page = next
        }
    }

    fun home() {
        load {
            store = app.verificationStore(user, registration, current)
            val credentials = if (registration.mode == TerminalMode.SHARED) app.activeOfflineSnapshot() else null
            snapshot = credentials?.verificationSnapshot(user, app.clock.instant())
            val member =
                credentials
                    ?.credentials
                    ?.singleOrNull { it.userId == user }
                    ?.name
                    ?.takeIf { snapshot != null && it.isNotBlank() }
            if (session == null) {
                val form = checkNotNull(store.resume(checkNotNull(snapshot)))
                val local = store.records().singleOrNull { it.form == form }
                check(current())
                person = member.orEmpty()
                if (local == null) VerificationPage.Editor(form) else localDetail(local)
            } else {
                val api = app.verificationApi(session, registration, current)
                val me = runBlocking { api.auth.me() }.verifiedBody()
                check(current())
                check(me.id == user && me.personId != null && me.deviceId != null && me.orgUnitId != null)
                check(me.deviceKind == registration.deviceKind && me.deviceMode == registration.mode.name)
                check(!me.loginType.isNullOrBlank() && me.loginType != "OFFLINE_PIN" && me.mustChangePassword == false)
                val rights = me.permissions.orEmpty().toSet()
                modelAccess = "asset:class:view" in rights
                if (!VerificationAccess.allowed(registration.deviceKind, registration.mode, true, rights)) {
                    store.invalidate()
                    error("当前账号无核对权")
                }
                check(current())
                person = member ?: me.username.orEmpty()
                repo = VerificationRepository(store, api.verification, api.files, RetrofitMobileSyncGateway(api.sync), app.clock, current)
                VerificationPage.Home(store.records())
            }
        }
    }

    fun scan(editor: VerificationPage.Editor? = null) {
        if (current() && (online || editor != null)) page = VerificationPage.Scan(editor)
    }

    fun scanned(
        round: VerificationPage.Scan,
        raw: String,
    ) {
        if (page !== round || !current()) return
        val route = assetRoute(raw)
        val editor = round.editor
        if (editor != null) {
            val installed = editor.form.basis.locationCode
            if (route !is QrRoute.Location || (installed != null && installed != route.code)) {
                editor.warning = "请扫本次核对对应的位置码，不可替换安装位置"
                page = editor
                return
            }
            editor.warning = null
            page = VerificationPage.Camera(editor, WatermarkLocation.Qr(raw))
        } else if (route == null) {
            page = VerificationPage.Notice("请扫描设备本体码或位置码")
        } else {
            load { VerificationPage.Editor(checkNotNull(repo).open(raw, snapshot)) }
        }
    }

    fun searchModels(editor: VerificationPage.Editor) {
        if (page !== editor || !current() || !online || !modelAccess || editor.searching) return
        val query = editor.query.trim()
        editor.choices = emptyList()
        editor.hint = ""
        editor.searching = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { checkNotNull(repo).models(editor.form, query) }
                if (!current() || page !== editor || editor.query.trim() != query) return@launch
                val source =
                    result.items.firstOrNull {
                        it.id ==
                            editor.form.basis.original
                                ?.modelId
                    }
                if (query.isEmpty() || source != null) editor.originalModel = source
                editor.choices = result.items
                editor.hint =
                    when {
                        result.more -> "仅列前 20 项，请缩小型号范围"
                        result.items.isEmpty() -> "当前范围没有匹配的型号"
                        else -> ""
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: MobileHttpResponseException) {
                editor.choice = null
                editor.originalModel = null
                editor.hint = "请重新扫码核实原件、安装和权限"
                if (failure.requiresReauthentication || failure.requiresRemoteWipe || failure.requiresUpgrade) {
                    withContext(Dispatchers.IO) { if (current()) app.handleHttpFailure(failure) }
                }
            } catch (_: Exception) {
                editor.hint = "未能核实型号，请检查网络并重新扫码"
            } finally {
                editor.searching = false
            }
        }
    }

    fun capture(editor: VerificationPage.Editor) {
        if (page !== editor || !current() || person.isBlank()) return
        if (editor.form.basis.target.equipmentId == null) {
            page = VerificationPage.Camera(editor, WatermarkLocation.Qr(editor.form.raw))
        } else {
            scan(editor)
        }
    }

    fun captured(
        camera: VerificationPage.Camera,
        at: Instant,
        bytes: ByteArray,
    ) {
        if (page !== camera || !current()) return
        val editor = camera.editor
        val shot = runCatching { PlateShot.capture(at, checkedJpeg(bytes)) }.getOrNull()
        if (shot == null) {
            editor.warning = "照片不完整，请重新拍摄"
        } else {
            editor.warning = null
            editor.shots += shot
        }
        page = editor
    }

    fun cancelCamera(
        round: VerificationPage,
        failed: Boolean = false,
    ) {
        if (page !== round || !current()) return
        val editor =
            when (round) {
                is VerificationPage.Scan -> round.editor
                is VerificationPage.Camera -> round.editor
                else -> return
            }
        if (editor != null) {
            editor.warning = if (failed) "相机不可用，请检查相机权限" else null
            page = editor
        } else if (failed) {
            page = VerificationPage.Notice("扫码不可用，请检查终端和相机权限")
        } else {
            home()
        }
    }

    private fun checkedJpeg(bytes: ByteArray): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        check(bounds.outMimeType == "image/jpeg" && bounds.outWidth > 0 && bounds.outHeight > 0)
        check(bytes.size >= MIN_JPEG_MARKER_BYTES && bytes[bytes.size - 2] == 0xff.toByte() && bytes.last() == 0xd9.toByte())
        val options = BitmapFactory.Options().apply { inSampleSize = 4 }
        checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)).recycle()
        return bytes
    }

    private fun localDetail(record: VerificationRecord): VerificationPage.Detail {
        check(record.attempt == null && record.localOpId != null)
        store.requireCurrent(record)
        return VerificationPage.Detail(VerificationDetail(record, null, record.photos.map { checkedJpeg(store.photo(it)) }, null))
    }

    private fun detail(record: VerificationRecord): VerificationPage.Detail {
        val inspected = checkNotNull(repo).inspect(record)
        inspected.photos.forEach { checkedJpeg(it) }
        return VerificationPage.Detail(inspected)
    }

    fun view(record: VerificationRecord) {
        if (online && page is VerificationPage.Home) load { detail(record) }
    }

    fun refresh(screen: VerificationPage.Detail) {
        if (online && page === screen) load { detail(screen.value.record) }
    }

    fun save(
        editor: VerificationPage.Editor,
        direct: Boolean,
    ) {
        if (page !== editor || (direct && !online)) return
        val result = editor.result ?: return
        val proposal = editor.changes()
        val shots = editor.shots
        val click = Instant.ofEpochMilli(app.clock.millis())
        load {
            val record =
                if (direct) {
                    checkNotNull(repo).prepareDirect(editor.form, result, proposal, shots, click)
                } else {
                    store.save(editor.form, result, proposal, shots, false, click)
                }
            if (record.attempt == null) localDetail(record) else detail(checkNotNull(repo).send(record))
        }
    }

    fun send(screen: VerificationPage.Detail) {
        if (!online || page !== screen || screen.value.action == null) return
        val click = Instant.ofEpochMilli(app.clock.millis())
        load {
            val record = screen.value.record
            val draft = screen.value.remote.takeIf { record.attempt?.step == VerificationStep.APPLIED }
            detail(checkNotNull(repo).send(record, draft, click))
        }
    }
}

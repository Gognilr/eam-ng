package com.plant.eam.app.feature.project

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.plant.eam.app.EamApplication
import com.plant.eam.app.device.CameraQrScanner
import com.plant.eam.app.generated.model.ProjectCommand
import com.plant.eam.app.generated.model.ProjectFile
import com.plant.eam.app.generated.model.ProjectIdentity
import com.plant.eam.app.generated.model.ProjectScan
import com.plant.eam.app.generated.model.ProjectView
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.UUID
import java.util.zip.GZIPOutputStream

private const val COMPLETE_PERCENT = 100

@Composable
internal fun signatureInk(
    enabled: Boolean,
    submit: (ByteArray, ByteArray) -> Unit,
) {
    val segments = remember { mutableStateListOf<Pair<Offset, Offset>>() }
    val strokes = remember { org.json.JSONArray() }
    var previous by remember { mutableStateOf(Offset.Zero) }
    Text("本人已核对上方内容，请在白色区域手写签名。")
    Canvas(
        Modifier.fillMaxWidth().height(160.dp).background(Color.White).pointerInput(enabled) {
            fun point(p: Offset) =
                org.json
                    .JSONObject()
                    .put("x", p.x.toDouble())
                    .put("y", p.y.toDouble())
                    .put("t", android.os.SystemClock.elapsedRealtime())
            if (enabled) {
                detectDragGestures(
                    onDragStart = {
                        previous = Offset(it.x / size.width, it.y / size.height)
                        strokes.put(org.json.JSONArray().put(point(previous)))
                    },
                    onDrag = { event, _ ->
                        event.consume()
                        val next = Offset(event.position.x / size.width, event.position.y / size.height)
                        strokes.getJSONArray(strokes.length() - 1).put(point(next))
                        segments.add(previous to next)
                        previous = next
                    },
                )
            }
        },
    ) {
        for ((a, b) in segments) {
            drawLine(
                Color.Black,
                Offset(a.x * size.width, a.y * size.height),
                Offset(
                    b.x * size.width,
                    b.y * size.height,
                ),
                5f,
            )
        }
    }
    Row {
        Button(enabled = enabled, onClick = {
            segments.clear()
            while (strokes.length() > 0) strokes.remove(strokes.length() - 1)
        }) { Text("重签") }
        Button(enabled = enabled && segments.isNotEmpty(), onClick = {
            val bitmap = Bitmap.createBitmap(960, 360, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)
            val pen = android.graphics.Paint().apply { strokeWidth = 5f }
            for ((a, b) in segments) canvas.drawLine(a.x * 960, a.y * 360, b.x * 960, b.y * 360, pen)
            val image = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, image)
            bitmap.recycle()
            val data = ByteArrayOutputStream()
            GZIPOutputStream(data).use {
                it.write(
                    org.json
                        .JSONObject()
                        .put("strokes", strokes)
                        .toString()
                        .toByteArray(),
                )
            }
            submit(image.toByteArray(), data.toByteArray())
        }) { Text("确认签署") }
    }
}

private data class IntentRow(
    val target: UUID,
    val person: UUID,
    val title: String,
)

private fun intents(file: ProjectFile): List<IntentRow> =
    buildList {
        for (b in file.briefings.orEmpty()) {
            if (b.revision != file.reviews?.size) continue
            val id = b.id ?: continue
            for (person in b.attendees.orEmpty() - b.signed.orEmpty().toSet()) {
                val kind = if (b.kind == "TECH") "技术交底" else "安全交底"
                add(IntentRow(id, person, "$kind · 第 ${b.revision} 版\n${b.content}"))
            }
        }
        for (v in file.changes.orEmpty()) {
            if (v.kind != "VISA" || v.status != "DRAFT" || v.signature != null) continue
            add(IntentRow(v.id ?: continue, v.person ?: continue, "现场签证 ${v.no} · ${v.amount} 元\n${v.note}"))
        }
        for (r in file.acceptance.orEmpty()) {
            if (r.signature != null) continue
            val item = file.items.orEmpty().firstOrNull { it.id == r.item }
            add(IntentRow(r.id ?: continue, r.person ?: continue, "验收 ${item?.title} · ${r.kind} · ${r.result}\n${r.note}"))
        }
    }

@Composable
internal fun projectScreen(
    app: EamApplication,
    registration: TerminalRegistration,
    session: ActiveMobileSession?,
    user: UUID,
    exit: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { ProjectStore(app, registration, session, user) }
    val coroutine = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<ProjectFile>>(emptyList()) }
    var detail by remember { mutableStateOf<ProjectView?>(null) }
    var pending by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var signing by remember(detail) { mutableStateOf<IntentRow?>(null) }
    var camera by remember(detail) { mutableStateOf(false) }
    var scan by remember(detail, signing) { mutableStateOf<ProjectScan?>(null) }
    var badge by remember(detail, signing) { mutableStateOf<ProjectIdentity?>(null) }
    var matched by remember(detail, badge) { mutableStateOf(false) }
    var retry by remember(detail, signing) { mutableStateOf<PendingSignature?>(null) }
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

    fun runAction(body: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = ""
        coroutine.launch {
            try {
                check(store.active())
                body()
                if (!store.active()) exit()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                notice = "未取得受理回执，请核对网络、权限和原单版本。已排队的记录可原号续传。"
                if (!store.active()) exit()
            } finally {
                busy = false
            }
        }
    }

    fun refresh() =
        runAction {
            detail = null
            rows = emptyList()
            rows = withContext(Dispatchers.IO) { store.board().rows.orEmpty() }
            if (rows.isEmpty()) notice = "当前没有可见项目"
        }

    fun sign(
        id: UUID,
        input: PendingSignature,
    ) = runAction {
        retry = input
        detail = withContext(Dispatchers.IO) { store.sign(id, input) }
        notice = "签认已回读，请核对签认人数。"
    }

    fun write(
        id: UUID,
        action: String? = null,
        command: ProjectCommand? = null,
    ) = runAction {
        if (action != null) withContext(Dispatchers.IO) { store.queue(id, action, requireNotNull(command)) }
        pending = true
        if (session == null) {
            notice = "已保存待传原稿，联网后须回读服务端结果。"
        } else {
            try {
                detail = withContext(Dispatchers.IO) { store.send(id) }
                notice = "已回读第 ${detail?.file?.version} 版"
            } finally {
                pending = withContext(Dispatchers.IO) { store.pending(id) }
            }
        }
    }
    LaunchedEffect(Unit) { refresh() }
    BackHandler {
        if (camera) {
            camera = false
        } else if (detail != null && !busy) {
            refresh()
        } else if (!busy) {
            exit()
        }
    }
    val file = detail?.file
    val id = file?.id
    val target = signing
    if (camera && id != null && target != null) {
        CameraPermissionGate {
            CameraQrScanner(
                onPayload = { text ->
                    camera = false
                    runAction {
                        val request = ProjectScan(target.target, target.person, text.trim())
                        badge = withContext(Dispatchers.IO) { store.inspect(id, request) }
                        scan = request
                    }
                },
                onError = {
                    camera = false
                    notice = "未读到准入证"
                },
            )
        }
        return
    }
    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row {
            Button(enabled = !busy, onClick = exit) { Text("返回首页") }
            Button(enabled = !busy, onClick = ::refresh) { Text("项目清单") }
        }
        if (session == null) Text("离线原稿 · 只读上次缓存，不能确认现场身份或开工。")
        if (notice.isNotEmpty()) Text(notice)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (file == null || id == null) {
            for (r in rows) {
                Button(enabled = !busy, onClick = {
                    runAction {
                        val key = requireNotNull(r.id)
                        pending = withContext(Dispatchers.IO) { store.pending(key) }
                        detail = withContext(Dispatchers.IO) { store.detail(key, requireNotNull(r.version)) }
                    }
                }) { Text("${r.number} · ${r.title}") }
            }
        } else {
            val actions = detail?.availableActions.orEmpty()
            var waiting by remember(id) { mutableStateOf(true) }
            Text("${file.number}　${file.title} · 第 ${file.version} 版", style = MaterialTheme.typography.titleLarge)
            Text("现场开工须另核人员、机具、票据及隔离。")
            for (r in detail?.readiness.orEmpty()) Text("${r.state}　${r.missing.orEmpty().joinToString("、")}")
            key(id, file.version) {
                siteRecords(
                    app,
                    store,
                    requireNotNull(detail),
                    session != null,
                    busy || pending,
                    { waiting = it },
                    { version ->
                        runAction { detail = withContext(Dispatchers.IO) { store.detail(id, version) } }
                    },
                )
            }
            if (pending) Button(enabled = !busy && session != null, onClick = { write(id) }) { Text("续传原操作") }
            for (item in file.items.orEmpty()) {
                key(item.id, file.version) {
                    HorizontalDivider()
                    val order = detail?.orders.orEmpty().firstOrNull { it.id == item.order }
                    Text("${item.title} · ${order?.no ?: "未生成工单"} · ${item.percent}%")
                    if (!waiting && !pending && "progress" in actions && order != null) {
                        var percent by remember { mutableStateOf((item.percent ?: 0).toFloat()) }
                        Slider(percent, { percent = it }, valueRange = 0f..99f)
                        Button(enabled = !busy, onClick = {
                            write(
                                id,
                                "progress",
                                ProjectCommand(
                                    version = file.version,
                                    item = item.id,
                                    percent = percent.toInt(),
                                    sourceVersion = order.version,
                                ),
                            )
                        }) { Text("填报 ${percent.toInt()}%") }
                    }
                }
            }
            for (m in file.milestones.orEmpty()) {
                key(m.id, file.version) {
                    Text("${m.title} · 计划 ${m.planned} · ${m.percent}%")
                    if ("milestone" in actions && !waiting && !pending) {
                        var pct by remember { mutableStateOf((m.percent ?: 0).toFloat()) }
                        Slider(pct, { pct = it }, valueRange = 0f..100f)
                        Button(enabled = !busy, onClick = {
                            write(
                                id,
                                "milestone",
                                ProjectCommand(
                                    version = file.version,
                                    target = m.id,
                                    note = m.title,
                                    date = m.planned,
                                    actual =
                                        if (pct.toInt() ==
                                            COMPLETE_PERCENT
                                        ) {
                                            LocalDate.now(app.clock)
                                        } else {
                                            null
                                        },
                                    percent = pct.toInt(),
                                ),
                            )
                        }) { Text("更新里程碑 ${pct.toInt()}%") }
                    }
                }
            }
            for (b in file.briefings.orEmpty()) {
                Text(
                    "第 ${b.revision} 版 · 已签 ${b.signed.orEmpty().size}/${b.attendees.orEmpty().size} 人　${b.content}",
                )
            }
            if (session != null && "sign" in actions && !waiting && !pending) {
                for (row in intents(file)) {
                    Button(enabled = !busy, onClick = {
                        signing = row
                        scan = null
                        badge = null
                        matched = false
                        retry = null
                        camera = true
                    }) { Text("${row.title} · 扫准入证（尾号 ${row.person.toString().takeLast(6)}）") }
                }
            }
            val identity = badge
            val request = scan
            if (target != null && identity != null && request != null) {
                Text(target.title)
                val photo =
                    remember(identity) {
                        val bytes = Base64.decode(identity.photo, Base64.DEFAULT)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                if (photo != null) {
                    Image(photo.asImageBitmap(), "准入证照片", Modifier.fillMaxWidth().height(160.dp))
                    Row {
                        Checkbox(matched, { matched = it }, enabled = !busy && retry == null)
                        Text("已当面核对 ${identity.name} 本人及准入证照片")
                    }
                    val previous = retry
                    if (previous != null) {
                        Button(enabled = !busy, onClick = { sign(id, previous) }) { Text("原号续传签认") }
                    } else if (matched) {
                        key(identity) {
                            signatureInk(
                                !busy,
                            ) { image, data -> sign(id, store.capture(request, identity, requireNotNull(file.version), image, data)) }
                        }
                    }
                }
            }
        }
    }
}

@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.device.CameraQrScanner
import com.plant.eam.app.device.PrivatePhotoCapture
import com.plant.eam.app.device.WatermarkLocation
import com.plant.eam.app.feature.demo.data.DemoDrafts
import com.plant.eam.app.feature.demo.data.DemoOption
import com.plant.eam.app.feature.demo.data.DemoPhoto
import com.plant.eam.app.feature.demo.data.DemoRecord
import com.plant.eam.app.feature.demo.data.RoomDemoRows
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private data class LocalPage(
    val drafts: DemoDrafts,
    val person: String?,
    val options: List<DemoOption>,
    val history: List<DemoRecord>,
    val valid: () -> Boolean,
)

@Composable
internal fun OfflineExampleScreen(
    app: EamApplication,
    onBack: () -> Unit,
) {
    val registration = app.terminalRegistration ?: return
    val window = (LocalContext.current as Activity).window
    DisposableEffect(window) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val restore = window.attributes.flags and flag == 0
        window.addFlags(flag)
        onDispose { if (restore) window.clearFlags(flag) }
    }
    val session = app.activeSession()
    if (session != null) {
        OnlineExampleScreen(app, session, registration, onBack)
        return
    }
    val user = app.offlineUserId ?: return
    var page by remember { mutableStateOf<LocalPage?>(null) }
    var status by remember { mutableStateOf("正在读取本机记录") }
    LaunchedEffect(user, registration) {
        val guard = app.offlineGuard(user, registration)
        val loaded =
            withContext(Dispatchers.IO) {
                runCatching {
                    check(guard())
                    val snapshot = checkNotNull(app.activeOfflineSnapshot())
                    val member = snapshot.credentials.single { it.userId == user }
                    val valid = {
                        val now = app.clock.instant()
                        guard() && now >= snapshot.synchronizedAt && now < snapshot.validUntil && now < member.expiresAt
                    }
                    val rows = RoomDemoRows(EamDatabase.get(app))
                    val drafts = DemoDrafts(rows, "$user|${registration.deviceNo}", app.clock, valid)
                    LocalPage(drafts, member.name, drafts.options(), drafts.history(), valid)
                }.getOrNull()
            }
        if (loaded != null && loaded.valid()) {
            page = loaded
            while (loaded.valid()) {
                delay(1000)
                if (loaded.options.any { app.clock.instant() >= Instant.parse(it.until) }) {
                    page = page?.copy(options = emptyList())
                }
            }
        }
        page = null
        status = "无法读取本机记录。请核对终端状态并由本人重新登录。"
    }
    val active = page
    if (active == null) {
        BackHandler(onBack = onBack)
        Column(Modifier.padding(24.dp)) {
            Text(status)
            TextButton(onClick = onBack) { Text("返回离线终端") }
        }
        return
    }
    var form by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<DemoRecord?>(null) }
    val entityId = form
    val record = selected
    Column(Modifier.fillMaxSize().imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("示例单据", style = MaterialTheme.typography.headlineSmall)
        Text("当前查看本机原件。请本人联网登录，从“本机记录与上传”核对后确认上传。")
        HorizontalDivider()
        when {
            entityId != null -> {
                key(entityId) {
                    NewRequest(app, active, entityId, { form = null }) { saved ->
                        page = active.copy(history = listOf(saved) + active.history)
                        form = null
                        selected = saved
                    }
                }
            }

            record != null -> {
                BackHandler { selected = null }
                TextButton(onClick = { selected = null }) { Text("返回本机记录") }
                SavedRequest(active.drafts, active.valid, record)
            }

            else -> {
                BackHandler(onBack = onBack)
                Text("本机记录 · ${active.history.size} 张", style = MaterialTheme.typography.titleLarge)
                if (active.options.isEmpty()) {
                    Text("没有可选审批人。请本人在这台设备联网登录并同步，确认有新建权限。")
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    if (active.history.isEmpty()) Text("还没有保存过示例单据。")
                    active.history.forEach { item ->
                        TextButton(
                            onClick = { if (active.valid()) selected = item },
                            modifier = Modifier.fillMaxWidth().height(64.dp),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(
                                    item.payload
                                        .getValue("title")
                                        .jsonPrimitive.content,
                                    maxLines = 1,
                                )
                                Text("${localTime(item.deviceTime)}  ·  ${if (item.fileIds.isEmpty()) "无照片" else "有照片"}  ·  本机原件")
                            }
                        }
                        HorizontalDivider()
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = onBack, modifier = Modifier.height(56.dp)) { Text("返回") }
                    Button(
                        onClick = { if (active.valid()) form = active.drafts.newForm() },
                        enabled = active.options.isNotEmpty(),
                        modifier = Modifier.weight(1f).height(56.dp),
                    ) { Text("新建示例单据") }
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.NewRequest(
    app: EamApplication,
    page: LocalPage,
    entityId: String,
    cancel: () -> Unit,
    saved: (DemoRecord) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<DemoOption?>(null) }
    var photo by remember { mutableStateOf<DemoPhoto?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var location by remember { mutableStateOf<WatermarkLocation.Qr?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val point = location
    val person = page.person

    fun closeCamera() {
        scanning = false
        location = null
    }
    BackHandler {
        if (scanning || point != null) {
            closeCamera()
        } else if (!saving) {
            cancel()
        }
    }
    if (scanning || point != null) {
        Text(if (point == null) "请扫描现场位置码，用于照片水印" else "拍摄一张照片")
        Box(Modifier.fillMaxWidth().weight(1f)) {
            CameraPermissionGate {
                if (point == null) {
                    CameraQrScanner(
                        onPayload = { code ->
                            scope.launch {
                                scanning = false
                                location = runCatching { WatermarkLocation.Qr(code) }.getOrNull()
                                if (location == null) message = "请扫描位置码，其他二维码不能用于拍照。"
                            }
                        },
                        onError = {
                            message = "无法扫码，仍可不带照片保存。"
                            closeCamera()
                        },
                    )
                } else if (!person.isNullOrBlank()) {
                    PrivatePhotoCapture(
                        app.clock,
                        point,
                        person,
                        entityId,
                        onPhoto = { time, bytes ->
                            if (page.valid()) photo = DemoPhoto.capture(time, bytes)
                            closeCamera()
                        },
                        onFailure = {
                            message = "拍照失败，请重试或不带照片保存。"
                            closeCamera()
                        },
                    )
                }
            }
        }
        OutlinedButton(onClick = ::closeCamera, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("返回填单") }
        return
    }
    val approver = chosen?.takeIf { it in page.options }
    Column(
        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            title,
            { title = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("标题（必填）") },
            singleLine = true,
            enabled = !saving,
        )
        OutlinedTextField(
            detail,
            { detail = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("说明（选填）") },
            minLines = 2,
            enabled = !saving,
        )
        Text("审批人（必选）", style = MaterialTheme.typography.titleMedium)
        Column(Modifier.fillMaxWidth().heightIn(max = 168.dp).verticalScroll(rememberScrollState())) {
            page.options.forEach { option ->
                TextButton(
                    onClick = { chosen = option },
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) {
                    RadioButton(selected = approver == option, onClick = null)
                    Text(option.name, Modifier.weight(1f).padding(start = 12.dp))
                }
            }
        }
        val attached = photo
        when {
            attached != null -> {
                PreviewPhoto(attached.jpeg)
                OutlinedButton(onClick = { photo = null }, enabled = !saving, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                    Text("移除照片")
                }
            }

            person.isNullOrBlank() -> {
                Text("缺少水印姓名，暂不能拍照。")
            }

            else -> {
                OutlinedButton(
                    onClick = {
                        message = null
                        scanning = true
                    },
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) { Text("扫位置码并拍照（可选）") }
            }
        }
    }
    val hint =
        when {
            page.options.isEmpty() -> "审批人选项已失效，请联网同步。"
            title.isBlank() -> "请填写标题"
            title.length > DemoDrafts.TITLE_LIMIT -> "标题最多 ${DemoDrafts.TITLE_LIMIT} 字"
            detail.length > DemoDrafts.DESCRIPTION_LIMIT -> "说明最多 ${DemoDrafts.DESCRIPTION_LIMIT} 字"
            approver == null -> "请选择审批人"
            else -> null
        }
    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    hint?.let { Text(it) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = cancel, enabled = !saving, modifier = Modifier.height(56.dp)) { Text("放弃填写") }
        Button(
            enabled = !saving && hint == null,
            modifier = Modifier.weight(1f).height(56.dp),
            onClick = {
                if (saving || approver == null) return@Button
                saving = true
                val attachment = photo
                scope.launch {
                    val result =
                        withContext(Dispatchers.IO) {
                            runCatching { page.drafts.save(entityId, title, detail, approver.id, attachment) }
                        }
                    if (result.isSuccess && page.valid()) {
                        saved(result.getOrThrow())
                    } else {
                        message = "未确认保存，请返回查看本机记录，核对登录和审批人。"
                        saving = false
                    }
                }
            },
        ) { Text(if (saving) "正在保存" else "保存到本机") }
    }
}

@Composable
internal fun SavedRequest(
    drafts: DemoDrafts,
    valid: () -> Boolean,
    record: DemoRecord,
    onPhotoReady: () -> Unit = {},
) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            record.payload
                .getValue("title")
                .jsonPrimitive.content,
            style = MaterialTheme.typography.titleLarge,
        )
        Text("已保存在本机 · ${localTime(record.deviceTime)}")
        Text("审批人  ${record.approverName}")
        record.payload["description"]?.let { Text(it.jsonPrimitive.content) }
        if (record.fileIds.isNotEmpty()) {
            var bytes by remember(record) { mutableStateOf<ByteArray?>(null) }
            var failed by remember(record) { mutableStateOf(false) }
            LaunchedEffect(record) {
                val result = withContext(Dispatchers.IO) { runCatching { drafts.photo(record) } }
                if (valid()) bytes = result.getOrNull()
                failed = bytes == null
            }
            bytes?.let { PreviewPhoto(it, onPhotoReady) } ?: Text(if (failed) "照片读取失败，原记录保留。" else "正在读取照片")
        }
    }
}

@Composable
private fun PreviewPhoto(
    bytes: ByteArray,
    onReady: () -> Unit = {},
) {
    val bitmap = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
    if (bitmap == null) {
        Text("无法预览照片")
    } else {
        Image(bitmap, "本机照片", Modifier.fillMaxWidth().height(240.dp))
        LaunchedEffect(bitmap) { onReady() }
    }
}

internal fun localTime(value: String): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault()).format(Instant.parse(value))

package com.plant.eam.app.feature.gate

import android.app.Activity
import android.graphics.BitmapFactory
import android.util.Base64
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.plant.eam.app.EamApplication
import com.plant.eam.app.device.CameraQrScanner
import com.plant.eam.app.device.FieldPhotoCapture
import com.plant.eam.app.device.WatermarkLocation
import com.plant.eam.app.generated.model.GateWrite
import com.plant.eam.app.generated.model.Pick
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.app.sync.UuidV7Generator
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.util.UUID

@Composable
internal fun gateScreen(
    app: EamApplication,
    registration: TerminalRegistration,
    session: ActiveMobileSession?,
    user: UUID,
    exit: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { GateStore(app, registration, session, user) }
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<GateState?>(null) }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf(false) }
    var capture by remember { mutableStateOf(false) }
    var point by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var area by remember(code) { mutableStateOf<UUID?>(null) }
    var photo by remember(code) { mutableStateOf<String?>(null) }
    var note by remember(code) { mutableStateOf("") }
    val qty = remember(code) { mutableStateMapOf<UUID, String>() }
    val serial = remember(code) { mutableStateMapOf<UUID, String>() }
    val window = data?.data
    val badge = window?.badges?.singleOrNull { it.code == code }
    val material = window?.materials?.singleOrNull { it.code == code }
    val queued = data?.pending.orEmpty().any { it.code == code }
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

    fun refresh(write: GateWrite? = null) {
        if (busy || !store.active()) return
        busy = true
        notice = ""
        scope.launch {
            try {
                val result =
                    withContext(Dispatchers.IO) {
                        if (write != null) store.enqueue(write)
                        if (session != null) store.synchronize() else store.state()
                    }
                if (!store.active()) {
                    exit()
                } else {
                    data = result
                    if (write != null) code = ""
                    if (result.pending.isNotEmpty()) notice = "仍有未确认操作，不能据此放行。"
                }
            } catch (_: Exception) {
                data = null
                notice = "未获确认。请核本人权限与网络，原机重新同步。"
                if (!store.active()) exit()
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(Unit) { refresh() }
    val labels = mapOf("IN" to "进厂", "OUT" to "出厂", "RETURN" to "返厂核对", "ANOMALY" to "记录异常")
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("出入核验", style = MaterialTheme.typography.titleLarge)
        Row {
            OutlinedButton(onClick = exit) { Text("返回") }
            Button(onClick = { refresh() }, enabled = !busy && session != null) { Text("同步与重试") }
        }
        Text(cacheTime(window?.cachedAt?.toString(), session != null))
        if (session == null) Text("离线仅供核对，采集记录须联网确认。")
        if (notice.isNotEmpty()) Text(notice, color = MaterialTheme.colorScheme.error)
        if (window != null) {
            Text("${window.mode} · ${if (window.manual == true) "扫码登记" else "闸机记录进出"} · 未确认 ${data?.pending?.size}")
            OutlinedTextField(point, { point = it }, label = { Text("岗亭") })
            Button(onClick = {
                code = ""
                camera = true
            }, enabled = !busy) { Text("扫描准入证或物资单") }
            if (code.isNotEmpty() && badge == null && material == null) Text("本机无对应授权记录，请联网核实。")
            if (badge != null) {
                Text("${badge.name} · ${badge.company} · ${badge.number}")
                badge.photo?.let { encoded ->
                    val bitmap =
                        remember(encoded) {
                            val bytes = Base64.decode(encoded, Base64.DEFAULT)
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap().also { bytes.fill(0) }
                        }
                    bitmap?.let { Image(it, "本人照片", Modifier.size(128.dp)) }
                }
                Text("${badge.validFrom} 至 ${badge.validTo} · 陪同 ${badge.escort ?: "未指定"}")
                if (badge.status != "VALID") Text("禁止入场，请核对培训、期限和限制", color = MaterialTheme.colorScheme.error)
                badge.items.orEmpty().forEach { Text("${it.name} ${it.quantity} ${it.unit}") }
                badge.zones.orEmpty().forEach { zone ->
                    OutlinedButton(onClick = { area = zone.locationId }) {
                        Text((if (area == zone.locationId) "已选 " else "") + zone.name.orEmpty())
                    }
                }
            }
            if (material != null) {
                Text("${material.number} · ${material.company} · ${material.reason}")
                Text("核对原件与附件 ${material.workOrder.orEmpty()} ${material.accessories.orEmpty()}")
                material.lines.orEmpty().forEach { line ->
                    line.id?.let { id ->
                        Text("${line.name} ${line.serial.orEmpty()} · 登记 ${line.planned} · 余 ${line.remaining} · 返 ${line.returned}")
                        OutlinedTextField(qty[id].orEmpty(), { qty[id] = it }, label = { Text("本次数量，不选留空") })
                        if (line.serial != null) OutlinedTextField(serial[id].orEmpty(), { serial[id] = it }, label = { Text("核对实物号") })
                    }
                }
                OutlinedTextField(note, { note = it }, label = { Text("异常说明") })
                Button(onClick = { capture = true }, enabled = !busy && point.isNotBlank()) {
                    Text(if (photo == null) "异常拍照" else "已留图，重新拍照")
                }
            }
            if (queued) Text("此单已有待核回执，请先同步。")
            (badge?.availableActions ?: material?.availableActions).orEmpty().forEach { action ->
                val exception = action == "ANOMALY"
                Button(
                    enabled =
                        !busy && !queued && point.isNotBlank() && (badge == null || area != null) &&
                            (if (exception) note.isNotBlank() && photo != null else note.isBlank() && photo == null),
                    onClick = {
                        val request =
                            runCatching {
                                val lines =
                                    if (exception) {
                                        emptyList()
                                    } else {
                                        material?.lines.orEmpty().mapNotNull { line ->
                                            val id = requireNotNull(line.id)
                                            val count = qty[id]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                                            Pick(id, count.toBigDecimal(), serial[id]?.trim())
                                        }
                                    }
                                check(material == null || exception || lines.isNotEmpty())
                                GateWrite(
                                    UuidV7Generator.generate(app.clock.instant()),
                                    requireNotNull(badge?.version ?: material?.version),
                                    code,
                                    action,
                                    point.trim(),
                                    lines,
                                    OffsetDateTime.now(app.clock),
                                    area,
                                    note.takeIf { exception },
                                    photo,
                                    requireNotNull(window.deviceId),
                                )
                            }
                        request.onSuccess { refresh(it) }.onFailure { notice = "请核对原件、数量和实物号" }
                    },
                ) { Text((if (session == null) "采集" else "登记") + labels[action].orEmpty()) }
            }
        }
        data?.receipts?.asReversed()?.forEach { Text(it) }
    }
    if (camera) {
        CameraPermissionGate {
            CameraQrScanner(
                onPayload = {
                    code = it.trim()
                    camera = false
                },
                onError = {
                    notice = "未读到核验码"
                    camera = false
                },
            )
        }
    }
    if (capture && material != null) {
        CameraPermissionGate {
            FieldPhotoCapture(
                app.clock,
                WatermarkLocation.Gate(point, material.number.orEmpty()),
                user.toString(),
                requireNotNull(material.id).toString(),
                "核验",
                { _, bytes ->
                    photo = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    bytes.fill(0)
                    capture = false
                },
                {
                    notice = "未取得异常照片"
                    capture = false
                },
            )
        }
    }
}

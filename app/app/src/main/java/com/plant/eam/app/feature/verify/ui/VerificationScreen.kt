@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.feature.verify.ui

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.plant.eam.app.EamApplication
import com.plant.eam.app.device.CameraQrScanner
import com.plant.eam.app.device.FieldPhotoCapture
import com.plant.eam.app.device.HardwareScanner
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.feature.verify.data.offers
import com.plant.eam.app.generated.model.VerificationMobileView.Result
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

private val primary = Color(0xFF1F4B7A)
private val edge = RoundedCornerShape(4.dp)

@Composable
internal fun VerificationButton(
    text: String,
    modifier: Modifier = Modifier,
    main: Boolean = false,
    enabled: Boolean = true,
    click: () -> Unit,
) {
    val touch = modifier.heightIn(min = 56.dp)
    if (main) {
        Button(
            onClick = click,
            modifier = touch,
            enabled = enabled,
            shape = edge,
            colors = ButtonDefaults.buttonColors(containerColor = primary, contentColor = Color.White),
        ) { Text(text, fontSize = 17.sp) }
    } else {
        OutlinedButton(onClick = click, enabled = enabled, modifier = touch, shape = edge) {
            Text(text, fontSize = 17.sp, color = primary)
        }
    }
}

@Composable
internal fun VerificationScreen(
    app: EamApplication,
    session: ActiveMobileSession?,
    user: UUID,
    registration: TerminalRegistration,
    onExit: () -> Unit,
    scanner: HardwareScanner? = null,
) {
    val activity = LocalContext.current as Activity
    val lifecycle = (activity as LifecycleOwner).lifecycle
    val scope = rememberCoroutineScope()
    val model = remember { VerificationViewModel(app, session, user, registration, scope) }
    var foreground by remember { mutableStateOf(lifecycle.currentState == Lifecycle.State.RESUMED) }
    var remaining by remember { mutableStateOf(app.sessionRemainingMillis()) }
    var now by remember { mutableStateOf(app.clock.millis()) }

    fun exit() {
        model.close()
        onExit()
    }

    fun back() {
        when (val page = model.page) {
            is VerificationPage.Scan, is VerificationPage.Camera -> model.cancelCamera(page)
            is VerificationPage.Home, VerificationPage.Loading -> exit()
            else -> if (model.online) model.home() else exit()
        }
    }

    BackHandler { back() }
    DisposableEffect(model) {
        val window = activity.window
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val alreadySecure = window.attributes.flags and secure != 0
        window.addFlags(secure)
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        model.resume()
                        foreground = true
                    }

                    Lifecycle.Event.ON_PAUSE -> {
                        foreground = false
                        model.pause()
                    }

                    Lifecycle.Event.ON_STOP -> {
                        exit()
                    }

                    else -> {
                        Unit
                    }
                }
            }
        lifecycle.addObserver(observer)
        onDispose {
            model.close()
            lifecycle.removeObserver(observer)
            if (!alreadySecure) window.clearFlags(secure)
        }
    }
    LaunchedEffect(model) {
        var opened = false
        while (model.active()) {
            if (!opened && foreground) {
                opened = true
                model.home()
            }
            remaining = app.sessionRemainingMillis()
            now = app.clock.millis()
            delay(1000)
        }
        exit()
    }
    if (!foreground || !model.active()) return
    Surface(Modifier.fillMaxSize(), color = Color(0xFFF8F7F3), contentColor = Color(0xFF1C1D1A)) {
        Box(Modifier.safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxSize().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val minutes = ((remaining ?: 0L) + 59999) / 60000
                val who = model.person.ifBlank { "当前用户" }
                val idle = if (registration.mode == TerminalMode.SHARED) "  ·  $minutes 分钟后自动退出" else ""
                Text(who + idle, fontSize = 16.sp)
                Text(if (model.online) "现场核对" else "离线核对 · 仅存本机", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                val page = model.page
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    key(page) {
                        when (page) {
                            VerificationPage.Loading -> {
                                Text("正在核对，请保持本页打开。离开会停止后续传输。")
                            }

                            is VerificationPage.Notice -> {
                                Text(page.message, fontSize = 18.sp)
                            }

                            is VerificationPage.Home -> {
                                Home(page, model)
                            }

                            is VerificationPage.Scan -> {
                                Scan(page, scanner, model)
                            }

                            is VerificationPage.Editor -> {
                                VerificationEditor(page, model)
                            }

                            is VerificationPage.Detail -> {
                                VerificationReadback(page.value)
                            }

                            is VerificationPage.Camera -> {
                                CameraPermissionGate {
                                    FieldPhotoCapture(
                                        app.clock,
                                        page.location,
                                        model.person,
                                        page.editor.form.entityId,
                                        "现场核对",
                                        { at, bytes -> model.captured(page, at, bytes) },
                                        { model.cancelCamera(page, true) },
                                    )
                                }
                            }
                        }
                    }
                }
                HorizontalDivider()
                Actions(model, page, now, ::back)
            }
        }
    }
}

@Composable
private fun Home(
    page: VerificationPage.Home,
    model: VerificationViewModel,
) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("扫设备本体码核对原实物。现场多出设备时，扫位置码登记差异。", fontSize = 18.sp, lineHeight = 26.sp)
            Text("本机记录", modifier = Modifier.padding(top = 20.dp), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text("联网核实权限后查看。确认上传草稿后，还需另点提交核对。", fontSize = 16.sp)
        }
        if (page.records.isEmpty()) item { Text("本机尚无核对记录，请先扫码。") }
        itemsIndexed(page.records, key = { _, record -> record.form.entityId }) { index, record ->
            // 逐件核权前只使用本机序号，不展示对象、填写时间、原回执或照片。
            val number = page.records.size - index
            VerificationButton("核实并查看本机记录  $number", Modifier.fillMaxWidth()) { model.view(record) }
        }
    }
}

@Composable
private fun Actions(
    model: VerificationViewModel,
    page: VerificationPage,
    now: Long,
    back: () -> Unit,
) {
    val editor = page as? VerificationPage.Editor
    val detail = page as? VerificationPage.Detail
    val needs =
        when {
            editor == null -> null
            editor.result == null -> "请先选择核对结果"
            editor.result == Result.MISMATCH && editor.changes() == null -> "请至少填写或点选一项实际差异"
            else -> null
        }
    if (needs != null) Text(needs)
    val retryAt =
        detail
            ?.value
            ?.record
            ?.attempt
            ?.retryAt ?: 0L
    if (retryAt > now) Text("请在 ${(retryAt - now + 999) / 1000} 秒后按原号重试")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VerificationButton("返回", Modifier.weight(1f), click = back)
        when (page) {
            is VerificationPage.Home -> {
                VerificationButton("扫码核对", Modifier.weight(2f), main = true) { model.scan() }
            }

            is VerificationPage.Editor -> {
                val actions = page.form.basis.availableActions
                val direct = model.online && actions.offers("submit")
                if (actions.offers("confirm")) {
                    VerificationButton("存本机", Modifier.weight(1.2f), main = !direct, enabled = needs == null) { model.save(page, false) }
                }
                if (direct) {
                    VerificationButton("提交核对", Modifier.weight(1.5f), main = true, enabled = needs == null) { model.save(page, true) }
                }
            }

            is VerificationPage.Detail -> {
                val label = page.value.action
                if (label != null) {
                    VerificationButton(label, Modifier.weight(2f), main = true, enabled = retryAt <= now) { model.send(page) }
                } else if (model.online && page.value.record.attempt
                        ?.step == VerificationStep.APPLIED
                ) {
                    VerificationButton("刷新原单", Modifier.weight(2f)) { model.refresh(page) }
                }
            }

            else -> {
                Unit
            }
        }
    }
}

@Composable
private fun Scan(
    round: VerificationPage.Scan,
    scanner: HardwareScanner?,
    model: VerificationViewModel,
) {
    val scope = rememberCoroutineScope()
    val payload: (String) -> Unit = { raw -> scope.launch { model.scanned(round, raw) } }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (round.editor == null) "请扫设备本体码或位置码" else "请扫拍照位置码，用于铭牌水印，不改变设备安装关系", fontSize = 18.sp)
        if (scanner == null) {
            CameraPermissionGate {
                CameraQrScanner(onPayload = payload, onError = { model.cancelCamera(round, true) })
            }
        } else {
            Text("请使用终端扫码头")
            DisposableEffect(scanner) {
                val handle = runCatching { scanner.start(payload) }.onFailure { model.cancelCamera(round, true) }.getOrNull()
                onDispose { handle?.close() }
            }
        }
    }
}

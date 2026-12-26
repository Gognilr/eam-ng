@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.feature.scan.ui

import android.view.HapticFeedbackConstants
import android.view.SoundEffectConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.plant.eam.app.EamApplication
import com.plant.eam.app.device.CameraQrScanner
import com.plant.eam.app.device.HardwareScanner
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ink = Color(0xFF1F4B7A)
private val edge = RoundedCornerShape(4.dp)

@Composable
internal fun AssetScanButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
        shape = edge,
        colors = ButtonDefaults.buttonColors(containerColor = ink, contentColor = Color.White),
    ) { Text(label, fontSize = 18.sp) }
}

@Composable
internal fun AssetScanScreen(
    app: EamApplication,
    session: ActiveMobileSession,
    registration: TerminalRegistration,
    onBack: () -> Unit,
    scanner: HardwareScanner? = null,
) {
    val lifecycle = (LocalContext.current as LifecycleOwner).lifecycle
    val scope = rememberCoroutineScope()
    val model =
        remember {
            AssetScanViewModel(scope, app.assetScanRepository(session, registration), { app.canScanAsset(session, registration) }) {
                app.handleHttpFailure(it)
            }
        }

    fun leave() {
        model.close()
        onBack()
    }

    BackHandler { leave() }
    var foreground by remember { mutableStateOf(lifecycle.currentState == Lifecycle.State.RESUMED) }
    DisposableEffect(lifecycle) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> foreground = true
                    Lifecycle.Event.ON_PAUSE -> foreground = false
                    Lifecycle.Event.ON_STOP -> leave()
                    else -> Unit
                }
            }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            model.close()
        }
    }

    var remaining by remember { mutableStateOf(app.sessionRemainingMillis()) }
    LaunchedEffect(model) {
        while (app.canScanAsset(session, registration)) {
            remaining = app.sessionRemainingMillis()
            delay(1000)
        }
        leave()
    }
    Surface(Modifier.fillMaxSize(), color = Color(0xFFF8F7F3), contentColor = Color(0xFF1C1D1A)) {
        Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (session.mode == TerminalMode.SHARED) SharedHeader(app, session, remaining)
                val state = model.state
                Text(if (state is ScanState.Card) "设备简卡" else "扫码查设备", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (state) {
                        is ScanState.Reading -> {
                            key(state) {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("请扫设备本体码或位号牌上的位置码", fontSize = 18.sp)
                                    if (scanner == null) {
                                        CameraPermissionGate {
                                            if (foreground) Capture(model, state, null)
                                        }
                                    } else if (foreground) {
                                        Capture(model, state, scanner)
                                    }
                                }
                            }
                        }

                        ScanState.Loading -> {
                            Text("正在核对安装记录…", fontSize = 18.sp)
                        }

                        is ScanState.Message -> {
                            Text(state.text, fontSize = 18.sp)
                        }

                        is ScanState.Card -> {
                            Summary(state)
                        }
                    }
                }
                HorizontalDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = ::leave, modifier = Modifier.weight(1f).heightIn(min = 56.dp), shape = edge) {
                        Text("返回", fontSize = 18.sp, color = ink)
                    }
                    val label = if (state is ScanState.Card || state == ScanState.Loading) "扫下一件" else "重新扫码"
                    AssetScanButton(label, model::next, Modifier.weight(2f))
                }
            }
        }
    }
}

@Composable
private fun Capture(
    model: AssetScanViewModel,
    round: ScanState.Reading,
    scanner: HardwareScanner?,
) {
    // 每次前台采集独享作用域。权限弹窗或退后台会释放采集器并取消其排队回调。
    val scope = rememberCoroutineScope()
    val payload: (String) -> Unit = { raw -> scope.launch { model.accept(round, raw) } }
    if (scanner == null) {
        CameraQrScanner(onPayload = payload, onError = { model.unavailable(round) })
    } else {
        Text("请使用终端扫码头", fontSize = 18.sp)
        DisposableEffect(scanner) {
            val handle = runCatching { scanner.start(payload) }.onFailure { model.unavailable(round) }.getOrNull()
            onDispose { handle?.close() }
        }
    }
}

@Composable
private fun SharedHeader(
    app: EamApplication,
    session: ActiveMobileSession,
    remaining: Long?,
) {
    var person by remember { mutableStateOf("当前用户已登录") }
    LaunchedEffect(session, app.stateRevision) {
        person =
            withContext(Dispatchers.IO) {
                runCatching {
                    val snapshot = checkNotNull(app.activeOfflineSnapshot())
                    val member = snapshot.credentials.single { it.userId == session.userId }
                    val now = app.clock.instant()
                    check(now >= snapshot.synchronizedAt && now < snapshot.validUntil && now < member.expiresAt)
                    member.name
                }.getOrNull()
            } ?: "当前用户已登录"
    }
    val minutes = ((remaining ?: 0L) + 59999) / 60000
    Text("$person  ·  $minutes 分钟后自动退出", fontSize = 16.sp)
}

@Composable
private fun Summary(card: ScanState.Card) {
    val view = LocalView.current
    LaunchedEffect(card) {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        view.playSoundEffect(SoundEffectConstants.CLICK)
    }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(card.title, fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold)
        Text((if (card.byLocation) "位置编码  " else "设备编码  ") + card.code, fontFamily = FontFamily.Monospace, fontSize = 18.sp)
        card.locationName?.let { Text("位置名称  $it", fontSize = 18.sp) }
        Text(card.relation, fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
        card.status?.let { Text("使用状态  $it", fontSize = 18.sp) }
        HorizontalDivider()
        Text("属地  " + card.owner, fontSize = 18.sp)
        Text("专业编码  " + card.specialty, fontSize = 18.sp)
        Text("最近维修  " + card.repair, fontSize = 18.sp)
        Text("日常巡检  " + card.inspection, fontSize = 18.sp)
        HorizontalDivider()
        Text("资料时间  " + card.asOf, fontSize = 18.sp)
    }
}

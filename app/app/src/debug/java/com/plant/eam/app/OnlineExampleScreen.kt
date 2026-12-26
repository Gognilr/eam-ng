@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.feature.demo.data.DemoConfirmation
import com.plant.eam.app.feature.demo.data.DemoConfirmationRepository
import com.plant.eam.app.feature.demo.data.DemoRecord
import com.plant.eam.app.feature.demo.data.RoomDemoRows
import com.plant.eam.app.feature.demo.data.UploadStage
import com.plant.eam.app.network.AppApiFactory
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.app.sync.RetrofitMobileSyncGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

private data class OnlinePage(
    val repository: DemoConfirmationRepository,
    val person: String,
    val history: Map<DemoRecord, DemoConfirmation?>,
    val checked: Set<String> = emptySet(),
)

@Composable
internal fun OnlineExampleScreen(
    app: EamApplication,
    session: ActiveMobileSession,
    registration: TerminalRegistration,
    onBack: () -> Unit,
) {
    val lifecycle = (LocalContext.current as LifecycleOwner).lifecycle
    val foreground = remember { AtomicBoolean(lifecycle.currentState == Lifecycle.State.RESUMED) }
    val valid = { foreground.get() && app.canOpenExample(session, registration) }

    fun close() {
        foreground.set(false)
        onBack()
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) close() }
        lifecycle.addObserver(observer)
        onDispose {
            foreground.set(false)
            lifecycle.removeObserver(observer)
        }
    }

    var page by remember { mutableStateOf<OnlinePage?>(null) }
    var selected by remember { mutableStateOf<DemoRecord?>(null) }
    var hint by remember { mutableStateOf("正在核对登录和读取本机记录") }
    var now by remember { mutableLongStateOf(app.clock.millis()) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }

    fun handleFailure(error: Throwable) {
        if (error is MobileHttpResponseException &&
            (error.requiresRemoteWipe || error.requiresReauthentication || error.requiresUpgrade) &&
            app.canOpenExample(session, registration)
        ) {
            app.handleHttpFailure(error)
        }
    }
    LaunchedEffect(Unit) {
        while (valid()) {
            delay(1000)
            now = app.clock.millis()
        }
        close()
    }
    LaunchedEffect(Unit) {
        val loaded =
            withContext(Dispatchers.IO) {
                runCatching {
                    check(valid())
                    // 每个请求固定打开页面时的会话，绝不改取下一班的令牌。
                    val api =
                        AppApiFactory().forRegisteredTerminal(app, registration) {
                            if (!valid()) throw IOException("本次核对已结束")
                            session.accessToken
                        }
                    val owner = session.userId.toString() + "|" + registration.deviceNo
                    val repo =
                        DemoConfirmationRepository(
                            RoomDemoRows(EamDatabase.get(app)),
                            owner,
                            app.clock,
                            RetrofitMobileSyncGateway(api.sync),
                            api.files,
                            BuildConfig.VERSION_NAME,
                            valid,
                        )
                    val person = repo.access()?.takeIf { it.isNotBlank() } ?: session.userId.toString()
                    OnlinePage(repo, person, repo.drafts.history().associateWith { repo.progress(it) })
                }.onFailure(::handleFailure)
            }
        if (valid()) {
            page = loaded.getOrNull()
            hint = if (page == null) "无法核对记录。请检查网络、登录和示例单据权限。" else ""
        }
    }

    val active = page
    val record = selected

    fun back() {
        if (record == null || busy) {
            close()
        } else {
            selected = null
            hint = ""
        }
    }
    BackHandler { back() }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("本机记录与上传", style = MaterialTheme.typography.headlineSmall)
        if (active == null || !valid()) {
            Text(hint)
            OutlinedButton(onClick = ::close, modifier = Modifier.height(56.dp)) { Text("返回") }
            return@Column
        }
        val remaining = remember(now) { ((app.sessionRemainingMillis() ?: 0L) + 59999) / 60000 }
        Text(active.person + "  ·  " + remaining + " 分钟后自动退出")
        HorizontalDivider()
        if (record == null) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (active.history.isEmpty()) Text("当前账号在本机还没有示例单据。")
                active.history.forEach { (item, state) ->
                    TextButton(
                        onClick = { if (valid()) selected = item },
                        modifier = Modifier.fillMaxWidth().height(80.dp),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                item.payload
                                    .getValue("title")
                                    .jsonPrimitive.content,
                                maxLines = 1,
                            )
                            Text(localTime(item.deviceTime) + if (item.fileIds.isEmpty()) "  ·  无照片" else "  ·  有照片")
                            Text(status(state, item.entityId in active.checked))
                        }
                    }
                    HorizontalDivider()
                }
            }
            OutlinedButton(onClick = ::close, modifier = Modifier.height(56.dp)) { Text("返回") }
            return@Column
        }

        val state = active.history.getValue(record)
        var ready by remember(record) { mutableStateOf(record.fileIds.isEmpty()) }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            SavedRequest(active.repository.drafts, valid, record) { ready = true }
        }
        HorizontalDivider()
        val waiting = state?.stage == UploadStage.RETRY && now < state.retryAt
        Text(
            when {
                waiting -> {
                    val seconds = (checkNotNull(state).retryAt - now + 999) / 1000
                    if (busy) "服务器要求稍后重试，$seconds 秒后继续" else "$seconds 秒后可继续核对"
                }

                busy -> {
                    "正在上传，请保持在此页面"
                }

                else -> {
                    status(state, record.entityId in active.checked)
                }
            },
        )
        state?.let { Text("在线确认  " + localTime(it.confirmedAt)) }
        if (hint.isNotEmpty()) Text(hint, color = MaterialTheme.colorScheme.error)
        val action =
            when (state?.stage) {
                null -> "确认上传"
                UploadStage.CONFLICT, UploadStage.SAVED -> null
                UploadStage.CHECK, UploadStage.PARTS, UploadStage.COMPLETE -> "继续上传"
                else -> "核对原回执"
            }
        val canSend = !busy && ready && (state == null || now >= state.retryAt)
        if (action != null) Text(if (ready) "仅保存为服务器草稿，不提交审批。" else "请先核对照片，无法预览时不能上传。")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = ::back, modifier = Modifier.height(56.dp)) { Text(if (busy) "停止并返回" else "返回") }
            if (action != null) {
                Button(
                    enabled = canSend,
                    modifier = Modifier.weight(1f).height(56.dp),
                    onClick = {
                        if (busy || !valid()) return@Button
                        busy = true
                        hint = ""
                        scope.launch {
                            var previous = state
                            while (valid()) {
                                val result =
                                    withContext(Dispatchers.IO) {
                                        runCatching { active.repository.send(record, previous) }.onFailure(::handleFailure)
                                    }
                                if (!valid()) break
                                val next =
                                    result.getOrNull() ?: withContext(Dispatchers.IO) {
                                        runCatching { active.repository.progress(record) }.getOrNull()
                                    }
                                if (!valid()) break
                                val checked = if (result.isSuccess) active.checked + record.entityId else active.checked - record.entityId
                                page = active.copy(history = active.history + (record to next), checked = checked)
                                if (result.isFailure) {
                                    hint = "未取得有效回执。请检查网络、权限和本机原件后继续。"
                                    break
                                }
                                if (next?.stage != UploadStage.RETRY) break
                                previous = next
                                delay((next.retryAt - app.clock.millis()).coerceAtLeast(1L))
                            }
                            busy = false
                        }
                    },
                ) { Text(action) }
            }
        }
    }
}

private fun status(
    state: DemoConfirmation?,
    checked: Boolean,
): String =
    when (state?.stage) {
        null -> "仅存本机，未确认上传"
        UploadStage.CHECK -> "本机已确认，等待联网核对权限"
        UploadStage.PARTS -> "照片待续传，已收 " + state.received.size + " 片"
        UploadStage.COMPLETE -> "照片完成情况待核对"
        UploadStage.PUSH, UploadStage.REVIEW -> "服务器结果待核对，原件已保留"
        UploadStage.RETRY -> "服务器要求稍后重试，原件已保留"
        UploadStage.CONFLICT -> if (checked) "服务器拒绝保存，冲突原件已保留" else "本机有冲突记录，原件已保留"
        UploadStage.SAVED -> if (checked) "已保存服务器草稿" else "本机已收到回执，当前状态请在服务器核对"
    }

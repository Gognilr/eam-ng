package com.plant.eam.app.feature.project

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.plant.eam.app.EamApplication
import com.plant.eam.app.device.FieldPhotoCapture
import com.plant.eam.app.device.WatermarkLocation
import com.plant.eam.app.generated.model.ProjectView
import com.plant.eam.app.generated.model.SiteNote
import com.plant.eam.app.generated.model.SiteWindow
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

private val blindLabels =
    mapOf(
        "WAIT_INSTALL" to "待加",
        "INSTALLED" to "已加",
        "WAIT_REMOVE" to "待拆",
        "REMOVED" to "已拆",
        "RETAINED" to "按设计保留",
    )

@Composable
internal fun siteRecords(
    app: EamApplication,
    store: ProjectStore,
    view: ProjectView,
    online: Boolean,
    locked: Boolean,
    waiting: (Boolean) -> Unit,
    refresh: (Int) -> Unit,
) {
    val f = requireNotNull(view.file)
    val id = requireNotNull(f.id)
    val coroutine = rememberCoroutineScope()
    var page by remember { mutableStateOf<SiteWindow?>(null) }
    var pending by remember { mutableStateOf<SiteNote?>(null) }
    var notice by remember { mutableStateOf("") }
    var operator by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(true) }
    var camera by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf("") }
    var form by remember { mutableStateOf<SiteNote?>(null) }
    var title by remember { mutableStateOf("") }
    var evidence by remember { mutableStateOf<ByteArray?>(null) }
    LaunchedEffect(id, f.version) {
        try {
            pending = withContext(Dispatchers.IO) { store.pendingSite(id) }
            waiting(pending != null)
            operator = withContext(Dispatchers.IO) { store.operator() }
            notice = withContext(Dispatchers.IO) { store.siteResult(id) }
            page = withContext(Dispatchers.IO) { store.site(id, requireNotNull(f.version)) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            notice += " 现场清单待重新同步。"
        } finally {
            busy = false
        }
    }

    fun submit(input: SiteNote?) {
        if (busy || locked) return
        busy = true
        waiting(true)
        coroutine.launch {
            try {
                if (input != null) {
                    withContext(Dispatchers.IO) { store.queueSite(requireNotNull(page), action, input, evidence) }
                    form = null
                    evidence = null
                }
                if (online) {
                    val result = withContext(Dispatchers.IO) { store.sendSite(id) }
                    refresh(requireNotNull(result.version))
                } else {
                    notice = "已保存，联网后请本人续传。"
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                notice = "未取得回执，请保留原稿并核对权限和版本。"
            } finally {
                busy = false
                pending = withContext(Dispatchers.IO) { store.pendingSite(id) }
                waiting(pending != null)
            }
        }
    }
    if (notice.isNotEmpty()) Text(notice)
    pending?.let {
        Text("现场待传 · " + it.observed + " · " + it.note)
        if (online) Button(enabled = !busy && !locked, onClick = { submit(null) }) { Text("原号续传现场记录") }
    }
    val data = page ?: return
    val allowed = data.availableActions.orEmpty()
    val ready = !locked && !busy && pending == null

    fun edit(
        op: String,
        heading: String,
        value: SiteNote,
    ) {
        action = op
        title = heading
        form = value
        evidence = null
    }
    Text("现场清单 · " + data.refreshed)
    val selected = form
    if (selected != null) {
        BackHandler {
            if (camera) {
                camera = false
            } else if (!busy) {
                form = null
            }
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (camera) {
            Box(Modifier.fillMaxWidth().height(320.dp)) {
                CameraPermissionGate {
                    FieldPhotoCapture(
                        app.clock,
                        WatermarkLocation.Inspection(title, requireNotNull(f.number)),
                        operator,
                        requireNotNull(f.number),
                        "工程现场",
                        { at, bytes ->
                            evidence = bytes
                            form = selected.copy(observed = OffsetDateTime.ofInstant(at, app.clock.zone))
                            camera = false
                        },
                        {
                            camera = false
                            notice = "拍摄未完成"
                        },
                    )
                }
            }
            TextButton(onClick = { camera = false }) { Text("退出相机") }
            return
        }
        if (action == "daily") {
            Text("完成 " + selected.percent + "%")
            Slider((selected.percent ?: 0).toFloat(), { form = selected.copy(percent = it.toInt()) }, valueRange = 0f..99f)
        }
        if (action == "finding") {
            for ((k, v) in mapOf("DESIGN" to "设计漏项", "QUALITY" to "施工质量隐患", "UNFINISHED" to "未完工程")) {
                FilterChip(selected.kind == k, { form = selected.copy(kind = k) }, { Text(v) })
            }
            OutlinedTextField(selected.title.orEmpty(), { form = selected.copy(title = it) }, label = { Text("整改任务") })
            OutlinedTextField(selected.measure.orEmpty(), { form = selected.copy(measure = it) }, label = { Text("措施") })
            var person by remember { mutableStateOf("") }
            var day by remember { mutableStateOf("") }
            OutlinedTextField(person, {
                person = it
                form = selected.copy(person = runCatching { UUID.fromString(it.trim()) }.getOrNull())
            }, label = { Text("责任人账号 ID") })
            OutlinedTextField(day, {
                day = it
                form = selected.copy(date = runCatching { LocalDate.parse(it.trim()) }.getOrNull())
            }, label = { Text("期限 · 年-月-日") })
            FilterChip(selected.before == true, { form = selected.copy(before = true) }, { Text("开车前必须整改") })
            FilterChip(selected.before == false, { form = selected.copy(before = false) }, { Text("开车后整改") })
        }
        OutlinedTextField(selected.note.orEmpty(), { form = selected.copy(note = it) }, label = { Text("现场记录与依据") })
        val photo = action in setOf("finding", "blind-update")
        if (photo) Button(onClick = { camera = true }, enabled = ready) { Text(if (evidence == null) "拍照留证" else "已拍摄 · 重拍") }
        val complete =
            !selected.note.isNullOrBlank() && (!photo || evidence != null) &&
                (
                    action != "finding" || (
                        selected.kind != null && selected.before != null && selected.person != null &&
                            selected.date != null && !selected.title.isNullOrBlank() && !selected.measure.isNullOrBlank()
                    )
                )
        if (!complete) Text("请补齐现场记录及所需凭据。")
        Button(enabled = ready && complete, onClick = { submit(selected) }) { Text(if (online) "提交记录并回读" else "保存待传记录") }
        TextButton(enabled = !busy, onClick = { form = null }) { Text("取消") }
        return
    }
    for (o in data.orders.orEmpty()) {
        val item = f.items.orEmpty().firstOrNull { it.order == o } ?: continue
        val order = view.orders.orEmpty().firstOrNull { it.id == o } ?: continue
        Text(item.title + " · " + order.no + " · " + item.percent + "%")
        data.daily
            .orEmpty()
            .lastOrNull { it.order == o }
            ?.let { Text("上次日报 " + it.day + "　" + it.content) }
        if ("daily" in allowed) {
            Button(enabled = ready, onClick = {
                edit(
                    "daily",
                    item.title.orEmpty(),
                    SiteNote(item = item.id, order = o, sourceVersion = order.version, percent = item.percent),
                )
            }) { Text("填写日报") }
        }
    }
    for (b in data.blinds.orEmpty()) {
        val name = b.spec?.code.orEmpty() + " · " + b.spec?.pipe
        Text(name + " · " + blindLabels[b.state] + if (b.confirmed == true) " · 已确认" else " · 待确认")
        Text(
            listOfNotNull(
                b.spec?.specification,
                b.spec?.material,
                b.spec?.medium,
                b.spec?.temperature,
                b.spec?.pressure,
            ).joinToString(" / "),
        )
        b.history.orEmpty().forEach { Text(it.observed.toString() + " · " + blindLabels[it.state] + " · " + it.note) }
        b.availableActions.orEmpty().forEach { state ->
            Button(
                enabled = ready,
                onClick = { edit("blind-update", name + " · " + blindLabels[state], SiteNote(target = b.id, kind = state)) },
            ) {
                Text("登记" + blindLabels[state])
            }
        }
    }
    for (v in data.checks.orEmpty()) {
        Text(v.category + "　" + v.title)
        Text(
            when (v.result) {
                "PASS" -> "已检查"
                "ISSUE" -> "已登记问题"
                else -> "待检查"
            },
        )
        if ("check" in allowed && v.result == null) {
            Button(enabled = ready, onClick = {
                edit("check", v.title.orEmpty(), SiteNote(target = v.id))
            }) { Text("记录检查通过") }
        }
        if ("finding" in allowed && v.result != "PASS") {
            Button(enabled = ready, onClick = {
                edit("finding", v.title.orEmpty(), SiteNote(target = v.id))
            }) { Text("登记三查四定") }
        }
    }
}

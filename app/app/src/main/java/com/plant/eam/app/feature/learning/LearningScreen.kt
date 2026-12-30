@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.feature.learning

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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.plant.eam.app.EamApplication
import com.plant.eam.app.device.FieldPhotoCapture
import com.plant.eam.app.device.WatermarkLocation
import com.plant.eam.app.generated.model.ArchiveDrawingEdition
import com.plant.eam.app.generated.model.Assignment
import com.plant.eam.app.generated.model.Company
import com.plant.eam.app.generated.model.ConsentForm
import com.plant.eam.app.generated.model.Course
import com.plant.eam.app.generated.model.Edition
import com.plant.eam.app.generated.model.Hit
import com.plant.eam.app.generated.model.IdentityCheck
import com.plant.eam.app.generated.model.Person
import com.plant.eam.app.generated.model.Registration
import com.plant.eam.app.generated.model.Scheme
import com.plant.eam.app.generated.model.Selection
import com.plant.eam.app.generated.model.StartExam
import com.plant.eam.app.generated.model.Submission
import com.plant.eam.app.generated.model.TerminalRights
import com.plant.eam.app.network.AppApiBundle
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.feature.login.CameraPermissionGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.UUID

@Composable
private fun Handwriting(
    enabled: Boolean,
    submit: (String) -> Unit,
) {
    val lines = remember { mutableStateListOf<Pair<Offset, Offset>>() }
    var previous by remember { mutableStateOf(Offset.Zero) }
    Text("阅读并同意后，请本人在下方手写签名")
    Canvas(
        Modifier.fillMaxWidth().height(160.dp).background(Color.White).pointerInput(enabled) {
            if (enabled) {
                detectDragGestures(
                    onDragStart = { previous = it },
                    onDrag = { event, _ ->
                        event.consume()
                        lines.add(
                            Offset(previous.x / size.width, previous.y / size.height) to
                                Offset(event.position.x / size.width, event.position.y / size.height),
                        )
                        previous = event.position
                    },
                )
            }
        },
    ) {
        for ((a, b) in lines) {
            drawLine(Color.Black, Offset(a.x * size.width, a.y * size.height), Offset(b.x * size.width, b.y * size.height), 5f)
        }
    }
    Row {
        Button(enabled = enabled, onClick = lines::clear) { Text("重签") }
        Button(enabled = enabled && lines.isNotEmpty(), onClick = {
            val bitmap = Bitmap.createBitmap(960, 360, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)
            val pen = android.graphics.Paint().apply { strokeWidth = 5f }
            for ((a, b) in lines) canvas.drawLine(a.x * 960, a.y * 360, b.x * 960, b.y * 360, pen)
            val data = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, data)
            bitmap.recycle()
            submit(Base64.encodeToString(data.toByteArray(), Base64.NO_WRAP))
        }) { Text("本人同意并留存签名") }
    }
}

@Composable
private fun Photo(
    encoded: String,
    description: String,
) {
    val bitmap =
        remember(encoded) {
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
    if (bitmap != null) {
        Image(bitmap.asImageBitmap(), description, Modifier.fillMaxWidth().height(186.dp))
    }
}

@Composable
private fun ExamForm(
    draft: ExamDraft,
    enabled: Boolean,
    online: Boolean,
    save: (ExamDraft) -> Unit,
    submit: (ExamDraft) -> Unit,
) {
    val paper = draft.sitting.paper.takeUnless { draft.sealed }
    val selected =
        remember(draft) {
            draft.submission
                ?.answers
                .orEmpty()
                .associate { it.questionId to it.choices }
        }
    var choices by remember(draft) { mutableStateOf(selected) }
    Text("第 ${draft.sitting.attemptNo} 次 · ${if (draft.sealed) "已封卷，等待回执" else "答题中"}")
    val editable = !draft.sealed && enabled
    for ((index, item) in paper?.questions.orEmpty().withIndex()) {
        val id = requireNotNull(item.id)
        Text("${index + 1}. ${item.stem}  " + if (item.kind == "MULTIPLE") "多选" else "单选")
        for ((i, text) in item.choices.orEmpty().withIndex()) {
            val prior = choices[id].orEmpty()
            val option = i.toString()
            Row {
                Checkbox(option in prior, enabled = editable, onCheckedChange = { checked ->
                    choices = choices + (
                        id to
                            when {
                                !checked -> prior - option
                                item.kind == "MULTIPLE" -> prior + option
                                else -> listOf(option)
                            }
                    )
                })
                Text(text)
            }
        }
    }

    fun answer() =
        Submission(
            paper?.questions.orEmpty().map { question ->
                val id = requireNotNull(question.id)
                Selection(id, choices[id].orEmpty())
            },
            paper == null,
        )
    if (editable && paper != null) Button(onClick = { save(draft.copy(submission = answer())) }) { Text("本机保存答题进度") }
    if (!draft.sealed || online) {
        Button(
            enabled = enabled,
            onClick = { submit(if (draft.sealed) draft else draft.copy(submission = answer(), sealed = true)) },
        ) {
            Text(
                when {
                    draft.sealed -> "按原卷补交"
                    !online -> "离线封卷，联网后补交"
                    paper == null -> "已阅读并理解安全告知"
                    else -> "确认交卷"
                },
            )
        }
    }
}

@Composable
internal fun LearningScreen(
    app: EamApplication,
    registration: TerminalRegistration,
    session: ActiveMobileSession?,
    user: UUID,
    exit: () -> Unit,
) {
    val store = remember { LearningStore(app, registration, session, user) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val api = remember { session?.let { app.learningApi(it, registration) } }
    var mode by remember { mutableStateOf("首页") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var rights by remember { mutableStateOf<TerminalRights?>(null) }
    var readings by remember { mutableStateOf<List<Assignment>>(emptyList()) }
    var companies by remember { mutableStateOf<List<Company>>(emptyList()) }
    var drafts by remember { mutableStateOf<List<ExamDraft>>(emptyList()) }
    var draft by remember { mutableStateOf<ExamDraft?>(null) }
    var original by remember { mutableStateOf<Edition?>(null) }
    var assignment by remember { mutableStateOf<Assignment?>(null) }
    var results by remember { mutableStateOf<List<Hit>>(emptyList()) }
    var media by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var drawings by remember { mutableStateOf<List<ArchiveDrawingEdition>>(emptyList()) }
    var drawing by remember { mutableStateOf<ArchiveDrawingEdition?>(null) }

    DisposableEffect(context) {
        val window = (context as Activity).window
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val prior = window.attributes.flags and flag != 0
        window.addFlags(flag)
        val lifecycle = (context as LifecycleOwner).lifecycle
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) exit() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (!prior) window.clearFlags(flag)
        }
    }

    fun launch(action: suspend () -> Unit) {
        if (busy || !store.active()) return
        busy = true
        status = ""
        scope.launch {
            try {
                action()
                if (!store.active()) exit()
            } catch (_: Exception) {
                status = "未取得回执。请核对网络、本人权限与资料有效期，交卷请按原号重试。"
                if (!store.active()) exit()
            } finally {
                busy = false
            }
        }
    }

    suspend fun load() {
        media = null
        drawing = null
        drawings = emptyList()
        assignment = null
        original = null
        mode = "首页"
        draft = null
        drafts = emptyList()
        if (api == null) {
            drafts = withContext(Dispatchers.IO) { store.pending() }
            return
        }
        rights = null
        companies = emptyList()
        readings = emptyList()
        results = emptyList()
        rights = api.contractor.mobileContractorRights().accepted()
        if (rights?.proctor == true) {
            val pending =
                api.contractor
                    .mobileContractorPending()
                    .accepted()
                    .items
                    .orEmpty()
            drafts =
                withContext(Dispatchers.IO) {
                    store.restrictOffline(pending.mapNotNull { it.id }.toSet())
                    val local = store.pending()
                    pending.map { row ->
                        val active = local.singleOrNull { it.sitting == row } ?: ExamDraft(row)
                        store.save(active)
                        active
                    } + local.filter { saved -> saved.sealed && pending.none { it.id == saved.sitting.id } }
                }
        } else {
            withContext(Dispatchers.IO) { store.restrictOffline(emptySet()) }
        }
        if (rights?.proctor == true || rights?.enroll == true) {
            companies =
                api.contractor
                    .mobileContractorCompanies()
                    .accepted()
                    .items
                    .orEmpty()
        }
        readings =
            api.library
                .mobileKnowledgeAssigned()
                .accepted()
                .items
                .orEmpty()
    }
    LaunchedEffect(Unit) { launch { load() } }
    BackHandler { if (mode == "首页" || busy) exit() else launch { load() } }

    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row {
            Button(onClick = exit) { Text("返回工作台") }
            if (mode != "首页") Button(enabled = !busy, onClick = { launch { load() } }) { Text("学习首页") }
        }
        Text(if (api == null) "离线答题 · 仅本人本机已下载试卷" else "资料与培训 · $mode")
        if (status.isNotEmpty()) Text(status)
        if (busy) Text("正在处理…")
        val current = original
        val sheet = drawing
        val exam = draft
        when {
            exam != null -> {
                key(exam.sitting.id) {
                    ExamForm(
                        exam,
                        !busy,
                        api != null,
                        save = { next ->
                            launch {
                                withContext(Dispatchers.IO) { store.save(next) }
                                draft = next
                                status = "已加密保存在本机"
                            }
                        },
                        submit = { next ->
                            launch {
                                if (!exam.sealed) withContext(Dispatchers.IO) { store.save(next) }
                                draft = next
                                if (api != null) {
                                    val id = requireNotNull(next.sitting.id)
                                    val result = api.contractor.mobileContractorSubmit(id, requireNotNull(next.submission)).accepted()
                                    check(result.id == id && result.finishedAt != null)
                                    withContext(Dispatchers.IO) { store.discard(id) }
                                    load()
                                    status = "成绩 ${result.score} 分 · " + if (result.passed == true) "合格至 ${result.validTo}" else "未通过"
                                } else {
                                    status = "已封卷。联网后用原监考账号在原终端补交。"
                                }
                            }
                        },
                    )
                }
            }

            current != null && api != null -> {
                Text(if (current.revision == null) "${current.title} · ${current.id}" else "${current.title} · 第 ${current.revision} 版")
                Text(current.body.orEmpty())
                if (current.fileId != null) {
                    Button(enabled = !busy, onClick = {
                        launch {
                            media =
                                api.library
                                    .mobileKnowledgeMedia(requireNotNull(current.id))
                                    .accepted()
                                    .value
                        }
                    }) { Text("读取本版附件") }
                }
                media?.let { ControlledMedia(current.mime, it) }
                assignment?.takeIf { "confirm" in it.availableActions.orEmpty() }?.let { row ->
                    Button(enabled = !busy, onClick = {
                        launch {
                            api.library.mobileKnowledgeRead(requireNotNull(row.id), "confirm").accepted()
                            load()
                            status = "已记录本人阅读确认"
                        }
                    }) { Text("确认已阅读并理解") }
                }
            }

            sheet != null && api != null -> {
                Text("${sheet.number} · ${sheet.title} · ${sheet.revision} · ${sheet.status}")
                Text("位号 ${sheet.tag ?: "未关联位置"}")
                Text(sheet.note.orEmpty())
                Text(sheet.preview.orEmpty())
                if (sheet.pdf != null) {
                    Button(enabled = !busy, onClick = {
                        media = null
                        drawing = null
                        launch {
                            val id = requireNotNull(sheet.id)
                            val fresh = api.library.mobileKnowledgeDrawing(id).accepted()
                            check(fresh.id == id && fresh.pdf == sheet.pdf)
                            val file = api.library.mobileKnowledgeDrawingMedia(id).accepted()
                            check(store.active())
                            drawing = fresh
                            media = file.value
                        }
                    }) { Text("在线查看本版 PDF") }
                    media?.let { ControlledMedia("application/pdf", it) }
                }
                for (other in drawings) {
                    Button(enabled = !busy && other.id != sheet.id, onClick = {
                        media = null
                        drawing = null
                        launch { drawing = api.library.mobileKnowledgeDrawing(requireNotNull(other.id)).accepted() }
                    }) { Text("${other.number} · ${other.revision} · ${other.status}") }
                }
            }

            mode == "首页" -> {
                for (row in drafts) {
                    Button(enabled = !busy, onClick = {
                        draft = row
                        mode = "考试"
                    }) {
                        Text(if (row.sealed) "待补交 · ${row.sitting.id}" else "继续答题 · ${row.sitting.id}")
                    }
                }
                if (api != null) {
                    if (rights?.enroll == true) Button(enabled = !busy, onClick = { mode = "人员建档" }) { Text("人员建档") }
                    if (rights?.proctor == true) Button(enabled = !busy, onClick = { mode = "监考" }) { Text("核身、学习与考试") }
                    HorizontalDivider()
                    Text("我的宣贯")
                    for (row in readings) {
                        val proc = row.sourceId != null && row.route == "/pm/proc/${row.sourceId}"
                        Button(enabled = !busy && (proc || row.route?.startsWith("/knowledge/documents/") == true), onClick = {
                            launch {
                                val id = requireNotNull(row.sourceId)
                                val detail =
                                    if (proc) {
                                        val doc = api.library.mobileKnowledgeProcedure(id).accepted()
                                        check(doc.id == id && !doc.text.isNullOrBlank())
                                        Edition(id = id, title = doc.title, body = doc.text)
                                    } else {
                                        api.library.mobileKnowledgeOriginal(id).accepted()
                                    }
                                api.library.mobileKnowledgeRead(requireNotNull(row.id), "open").accepted()
                                assignment =
                                    api.library
                                        .mobileKnowledgeAssigned()
                                        .accepted()
                                        .items
                                        .orEmpty()
                                        .single { it.id == row.id }
                                mode = "阅读"
                                original = detail
                            }
                        }) { Text("${row.title} · ${if (row.confirmedAt == null) "截止 ${row.due}" else "已确认"}") }
                    }
                    OutlinedTextField(query, { query = it }, label = { Text("查图号、位号、规程和故障案例") })
                    Button(enabled = !busy && query.isNotBlank(), onClick = {
                        launch {
                            results =
                                api.library
                                    .mobileKnowledgeSearch(query.trim(), 0)
                                    .accepted()
                                    .items
                                    .orEmpty()
                        }
                    }) { Text("全文检索") }
                    for (hit in results) {
                        Text("${hit.title}\n${hit.snippet.orEmpty()}")
                        if (hit.docType == "PROC") {
                            Button(enabled = !busy, onClick = {
                                launch {
                                    val id = requireNotNull(hit.docId)
                                    val doc = api.library.mobileKnowledgeProcedure(id).accepted()
                                    check(doc.id == id && !doc.text.isNullOrBlank())
                                    original = Edition(id = id, title = doc.title, body = doc.text)
                                    mode = "原件"
                                }
                            }) { Text("查看本版规程") }
                        }
                        if (hit.docType == "DRAWING") {
                            Button(enabled = !busy, onClick = {
                                launch {
                                    val edition = api.library.mobileKnowledgeDrawing(requireNotNull(hit.docId)).accepted()
                                    val versions =
                                        api.library
                                            .mobileKnowledgeDrawings(
                                                equipmentId = requireNotNull(edition.equipment),
                                            ).accepted()
                                    check(store.active())
                                    drawings = versions
                                    drawing = edition
                                    media = null
                                    mode = "图纸与历史版本"
                                }
                            }) { Text("查看关联图纸") }
                        }
                        if (hit.docType == "KB_DOC") {
                            Button(enabled = !busy, onClick = {
                                launch {
                                    original = api.library.mobileKnowledgeOriginal(requireNotNull(hit.docId)).accepted()
                                    mode = "原件"
                                }
                            }) { Text("查看原版") }
                        }
                    }
                }
            }

            api != null -> {
                key(mode) {
                    RegistrationOrExam(app, api, registration, user, companies, mode == "人员建档", !busy, ::launch, { next ->
                        withContext(Dispatchers.IO) { store.save(next) }
                        draft = next
                        mode = "考试"
                    }, {
                        load()
                        status = "已登记，档案可在单位名录中查回"
                    })
                }
            }
        }
    }
}

@Composable
private fun RegistrationOrExam(
    app: EamApplication,
    api: AppApiBundle,
    registration: TerminalRegistration,
    user: UUID,
    companies: List<Company>,
    enroll: Boolean,
    enabled: Boolean,
    run: (suspend () -> Unit) -> Unit,
    onStart: suspend (ExamDraft) -> Unit,
    onRegistered: suspend () -> Unit,
) {
    val service = api.contractor
    var company by remember { mutableStateOf<Company?>(null) }
    var people by remember { mutableStateOf<List<Person>>(emptyList()) }
    var person by remember { mutableStateOf<Person?>(null) }
    var schemes by remember { mutableStateOf<List<Scheme>>(emptyList()) }
    var notices by remember { mutableStateOf<List<Course>>(emptyList()) }
    var scheme by remember { mutableStateOf<Scheme?>(null) }
    var course by remember { mutableStateOf<Course?>(null) }
    var media by remember { mutableStateOf<String?>(null) }
    var consent by remember { mutableStateOf<UUID?>(null) }
    var capture by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    var photo by remember { mutableStateOf<String?>(null) }
    var portrait by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var identity by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var confirmed by remember { mutableStateOf(false) }
    val request = remember(photo, identity) { UUID.randomUUID() }
    val selected = company
    val lesson = course
    when {
        selected == null -> {
            Text("请选择单位")
            for (row in companies.filter { if (enroll) "enroll" in it.availableActions.orEmpty() else it.admitted == true }) {
                Button(enabled = enabled, onClick = {
                    run {
                        if (enroll) {
                            notices =
                                service
                                    .mobileContractorNotices()
                                    .accepted()
                                    .items
                                    .orEmpty()
                        } else {
                            people =
                                service
                                    .mobileContractorDossier(requireNotNull(row.id))
                                    .accepted()
                                    .persons
                                    .orEmpty()
                            schemes =
                                service
                                    .mobileContractorSchemes()
                                    .accepted()
                                    .items
                                    .orEmpty()
                        }
                        company = row
                    }
                }) { Text(row.name.orEmpty()) }
            }
        }

        enroll && lesson == null -> {
            Text("请见证人选定当前生效的个人信息告知书")
            if (notices.isEmpty()) Text("没有可用的告知原件，不能采集个人信息")
            for (notice in notices) {
                Button(enabled = enabled, onClick = { course = notice }) { Text(notice.title.orEmpty()) }
            }
        }

        !enroll && person == null -> {
            Text("${selected.name} · 选择考生")
            for (row in people) {
                Button(enabled = enabled && "exam" in row.availableActions.orEmpty(), onClick = { person = row }) {
                    Text(
                        "${row.name} · ${row.identityMask} · ${if (row.evidence?.blocked == true) {
                            "限制中"
                        } else {
                            row.evidence
                                ?.passedLevels
                                .orEmpty()
                                .joinToString()
                        }}",
                    )
                }
            }
        }

        lesson == null -> {
            Text("请选择本次教育级别")
            for (row in schemes) {
                Button(enabled = enabled, onClick = {
                    run {
                        course = service.mobileContractorCourse(requireNotNull(row.id)).accepted()
                        scheme = row
                    }
                }) { Text("${row.name} · ${row.passScore} 分合格") }
            }
        }

        else -> {
            Text(lesson.title.orEmpty())
            Text(lesson.body.orEmpty())
            if (lesson.fileId != null) {
                Button(enabled = enabled, onClick = {
                    run {
                        media =
                            api.library
                                .mobileKnowledgeMedia(requireNotNull(lesson.id))
                                .accepted()
                                .value
                    }
                }) { Text("查看原版附件") }
                media?.let { ControlledMedia(lesson.mime, it) }
            }
            if (enroll && consent == null) {
                Handwriting(enabled) { ink ->
                    run {
                        consent =
                            requireNotNull(
                                service
                                    .mobileContractorConsent(
                                        ConsentForm(requireNotNull(selected.id), requireNotNull(lesson.id), ink),
                                    ).accepted()
                                    .value,
                            )
                    }
                }
            } else {
                if (enroll) {
                    OutlinedTextField(name, { name = it }, enabled = enabled, label = { Text("姓名") })
                    OutlinedTextField(phone, { phone = it }, enabled = enabled, label = { Text("联系电话") })
                } else {
                    Text("请 ${person?.name} 本人核验身份")
                }
                OutlinedTextField(
                    identity,
                    {
                        identity = it
                        portrait = null
                        confirmed = false
                    },
                    enabled = enabled,
                    label = { Text("本人身份证号") },
                    visualTransformation = PasswordVisualTransformation(),
                )
                if (identity.isNotBlank() && !capture) {
                    Button(enabled = enabled, onClick = {
                        capture = true
                        failure = false
                        confirmed = false
                        photo = null
                        portrait = null
                    }) {
                        Text("本人现场拍照")
                    }
                }
                if (capture) {
                    Box(Modifier.fillMaxWidth().height(360.dp)) {
                        CameraPermissionGate {
                            FieldPhotoCapture(
                                app.clock,
                                WatermarkLocation.Training(registration.deviceNo),
                                user.toString(),
                                requireNotNull(consent ?: scheme?.id).toString(),
                                if (enroll) "告知" else "培训",
                                { _, data ->
                                    photo = Base64.encodeToString(data, Base64.NO_WRAP)
                                    data.fill(0)
                                    capture = false
                                },
                                {
                                    failure = true
                                    capture = false
                                },
                            )
                        }
                    }
                }
                if (failure) Text("未取得现场照片，请重新拍照")
                photo?.let { image ->
                    Text("现场照片")
                    Photo(image, "现场照片")
                    if (enroll) {
                        Button(enabled = enabled && name.isNotBlank() && phone.isNotBlank() && identity.isNotBlank(), onClick = {
                            run {
                                service
                                    .mobileContractorEnroll(
                                        Registration(requireNotNull(consent), name, identity, phone, image),
                                    ).accepted()
                                onRegistered()
                            }
                        }) { Text("见证并登记") }
                    } else {
                        Button(enabled = enabled, onClick = {
                            run {
                                portrait =
                                    service.mobileContractorVerify(requireNotNull(person?.id), IdentityCheck(identity)).accepted().photo
                            }
                        }) { Text("核对档案照片") }
                        portrait?.let { stored ->
                            Text("档案照片")
                            Photo(stored, "档案照片")
                            Row {
                                Checkbox(confirmed, enabled = enabled, onCheckedChange = { confirmed = it })
                                Text("监考人确认本人、两张照片及身份一致")
                            }
                            Button(enabled = enabled && confirmed, onClick = {
                                run {
                                    val input =
                                        StartExam(request, requireNotNull(person?.id), requireNotNull(scheme?.id), identity, image, true)
                                    val sitting = service.mobileContractorStart(input).accepted()
                                    check(sitting.personId == person?.id && sitting.schemeId == scheme?.id)
                                    onStart(ExamDraft(sitting))
                                }
                            }) { Text("开始考试或确认告知") }
                        }
                    }
                }
            }
        }
    }
}

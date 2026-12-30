@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.plant.eam.app.device.CameraQrScanner
import com.plant.eam.app.feature.inspection.data.ANOMALY_REPORT
import com.plant.eam.app.feature.inspection.data.ANOMALY_VIEW
import com.plant.eam.app.feature.inspection.data.WORK_CREATE
import com.plant.eam.app.feature.inspection.data.WORK_EXECUTE
import com.plant.eam.app.feature.inspection.data.WORK_VIEW
import com.plant.eam.app.feature.inspection.ui.AnomalyScreen
import com.plant.eam.app.feature.inspection.ui.FieldWorkScreen
import com.plant.eam.app.feature.inspection.ui.InspectionScreen
import com.plant.eam.app.feature.inspection.ui.RepairScreen
import com.plant.eam.app.feature.learning.LearningScreen
import com.plant.eam.app.feature.learning.ScreenHelp
import com.plant.eam.app.feature.scan.ui.AssetScanButton
import com.plant.eam.app.feature.scan.ui.AssetScanScreen
import com.plant.eam.app.feature.scan.ui.OFFLINE_NOTE
import com.plant.eam.app.feature.verify.ui.VerificationScreen
import com.plant.eam.app.login.LoginShell
import com.plant.eam.app.login.PersonalLoginShell
import com.plant.eam.app.login.RegistrationShell
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.feature.login.CameraPermissionGate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

@Composable
fun EamAppShell(
    app: EamApplication,
    onEnroll: (String) -> Unit,
    onQuickLogin: (String, String, String) -> Unit,
    onPersonalLogin: (String, String) -> Unit,
    onPersonalUnlock: () -> Unit,
    onLogout: () -> Unit,
) {
    val revision = app.stateRevision
    val registration = app.terminalRegistration
    val session = app.activeSession()
    val offline = app.offlineUserId
    val allowExample =
        if (session == null) {
            offline != null && exampleAvailable(registration)
        } else {
            registration != null && app.canOpenExample(session, registration)
        }
    val canScan = session != null && registration != null && app.canScanAsset(session, registration)
    var scanOwner by remember(registration, canScan) { mutableStateOf<ActiveMobileSession?>(null) }
    val login = System.identityHashCode(session)
    val verifyUser = session?.userId ?: offline
    val canVerify =
        when {
            registration == null -> false
            session != null -> app.canVerify(session, registration)
            offline != null -> app.canContinueVerification(offline, registration)
            else -> false
        }
    val ticket = app.inspectionTicket?.takeIf { it.valid() && it.registration == registration && it.user == verifyUser }
    var inspecting by remember(ticket) { mutableStateOf<Boolean?>(null) }
    var fieldWork by remember(ticket) { mutableStateOf(false) }
    var patrolNote by remember(ticket) { mutableStateOf<String?>(null) }
    val onFieldWork: (() -> Unit)? = if (ticket != null && ticket.fieldRights.isNotEmpty()) ({ fieldWork = true }) else null
    var repairing by remember(ticket) { mutableStateOf(false) }
    var workId by remember(ticket) { mutableStateOf<UUID?>(null) }
    var anomalyId by remember(ticket) { mutableStateOf<UUID?>(null) }
    val onRepair: (() -> Unit)? =
        if (ticket != null && (
                if (ticket.epoch == null) {
                    WORK_VIEW in ticket.repairRights
                } else {
                    WORK_CREATE in ticket.repairRights || WORK_EXECUTE in ticket.repairRights
                }
            )
        ) {
            {
                workId = null
                repairing = true
            }
        } else {
            null
        }
    var urgent by remember(ticket) { mutableStateOf<Boolean?>(null) }
    val anomalyRights = ticket?.anomalyRights.orEmpty()
    val onAnomalies: (() -> Unit)? =
        if (ANOMALY_VIEW in anomalyRights || ANOMALY_REPORT in anomalyRights) ({ urgent = false }) else null
    val onUrgent: (() -> Unit)? = if (ANOMALY_REPORT in anomalyRights) ({ urgent = true }) else null
    val onInspect: (() -> Unit)? = if (ticket?.execute == true) ({ inspecting = false }) else null
    val onBindTag: (() -> Unit)? = if (ticket?.manage == true && session != null) ({ inspecting = true }) else null
    var verifying by remember(registration, login, offline, canVerify) { mutableStateOf(false) }
    val onVerify: (() -> Unit)? = if (canVerify) ({ verifying = true }) else null
    var showingExample by remember(offline, registration, login, allowExample) { mutableStateOf(false) }
    var atGate by remember(login, registration, offline) { mutableStateOf(false) }
    val onGate: (() -> Unit)? =
        if (registration != null && registration.deviceKind in setOf("EX_PAD", "EX_PHONE") &&
            verifyUser != null && app.requiredAppVersion == null
        ) {
            ({ atGate = true })
        } else {
            null
        }
    var permits by remember(login, registration, offline) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(session, registration) {
        if (session != null && registration != null && app.canScanAsset(session, registration)) {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.plant.eam.app.feature.permit
                        .PermitStore(app, registration, session, session.userId)
                        .flushStops()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // 原号继续留存，许可入口显示未受理数量。
            }
        }
    }
    val onPermit: (() -> Unit)? =
        if (registration != null && verifyUser != null && app.requiredAppVersion == null) ({ permits = true }) else null
    var professional by remember(login, registration, offline) { mutableStateOf(false) }
    var project by remember(login, registration, offline) { mutableStateOf(false) }
    val onProject: (() -> Unit)? =
        if (registration != null && verifyUser != null && app.requiredAppVersion == null &&
            registration.deviceKind in setOf("EX_PAD", "EX_PHONE")
        ) {
            ({ project = true })
        } else {
            null
        }
    var learning by remember(login, registration, offline) { mutableStateOf(false) }
    var showingLicenses by remember { mutableStateOf(false) }
    var scanTarget by remember { mutableStateOf<ScanTarget?>(null) }
    var loginQrCallback by remember { mutableStateOf<((String) -> Unit)?>(null) }

    @Suppress("UNUSED_VARIABLE")
    val observedRevision = revision

    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize()) {
                when {
                    permits && registration != null && verifyUser != null && onPermit != null -> {
                        key(login, verifyUser, registration) {
                            com.plant.eam.app.feature.permit.permitScreen(
                                app,
                                registration,
                                session,
                                verifyUser,
                                if (ticket != null && com.plant.eam.app.feature.inspection.data.HAZARD_REPORT in ticket.fieldRights) {
                                    { note ->
                                        patrolNote = note
                                        permits = false
                                        fieldWork = true
                                    }
                                } else {
                                    null
                                },
                            ) { permits = false }
                        }
                    }

                    atGate && registration != null && verifyUser != null && onGate != null -> {
                        key(login, verifyUser, registration) {
                            com.plant.eam.app.feature.gate
                                .gateScreen(app, registration, session, verifyUser) { atGate = false }
                        }
                    }

                    professional && registration != null && verifyUser != null && onProject != null -> {
                        key(login, verifyUser, registration) {
                            com.plant.eam.app.feature.specialty.professionalScreen(app, registration, session, verifyUser) {
                                professional =
                                    false
                            }
                        }
                    }

                    project && registration != null && verifyUser != null && onProject != null -> {
                        key(login, verifyUser, registration) {
                            com.plant.eam.app.feature.project
                                .projectScreen(app, registration, session, verifyUser) { project = false }
                        }
                    }

                    learning && registration != null && verifyUser != null -> {
                        key(login, verifyUser, registration) {
                            LearningScreen(app, registration, session, verifyUser) { learning = false }
                        }
                    }

                    showingLicenses -> {
                        OpenSourceLicensesScreen(onBack = { showingLicenses = false })
                    }

                    scanTarget != null -> {
                        QrScanScreen(
                            onCancel = {
                                scanTarget = null
                                loginQrCallback = null
                            },
                            onError = { message ->
                                app.showStatus(message)
                                scanTarget = null
                                loginQrCallback = null
                            },
                            onPayload = { payload ->
                                val target = scanTarget
                                scanTarget = null
                                when (target) {
                                    ScanTarget.ENROLLMENT -> onEnroll(payload)
                                    ScanTarget.SHARED_LOGIN -> loginQrCallback?.invoke(payload)
                                    null -> Unit
                                }
                                loginQrCallback = null
                            },
                        )
                    }

                    fieldWork && ticket != null -> {
                        key(ticket) {
                            FieldWorkScreen(app, ticket, patrolNote) {
                                fieldWork = false
                                patrolNote = null
                            }
                        }
                    }

                    repairing && ticket != null -> {
                        key(ticket, workId) {
                            RepairScreen(app, ticket, workId, { id ->
                                repairing = false
                                anomalyId = id
                                urgent = false
                            }) { repairing = false }
                        }
                    }

                    urgent != null && ticket != null -> {
                        key(ticket, urgent) {
                            AnomalyScreen(app, ticket, urgent == true, anomalyId, { id ->
                                workId = id
                                repairing = true
                            }) {
                                urgent = null
                                anomalyId = null
                            }
                        }
                    }

                    inspecting != null && ticket != null -> {
                        key(ticket, inspecting) {
                            InspectionScreen(app, ticket, inspecting == true) { inspecting = null }
                        }
                    }

                    verifying && canVerify && registration != null && verifyUser != null -> {
                        key(registration, login, verifyUser) {
                            VerificationScreen(app, session, verifyUser, registration, onExit = { verifying = false })
                        }
                    }

                    allowExample && showingExample -> {
                        key(offline, registration, login) {
                            OfflineExampleScreen(app) { showingExample = false }
                        }
                    }

                    session != null && registration != null && scanOwner === session && canScan -> {
                        AssetScanScreen(app, session, registration, onBack = { scanOwner = null })
                    }

                    session != null -> {
                        DashboardShell(
                            userMode = session.mode.name,
                            lastSyncAt = app.lastSuccessfulSync?.let(::formatInstant) ?: "尚无成功同步记录",
                            status = app.statusMessage,
                            minimumVersion = app.requiredAppVersion,
                            onPermit = onPermit,
                            onGate = onGate,
                            onProject = onProject,
                            onProfessional = if (onProject != null) ({ professional = true }) else null,
                            onLearn = { learning = true },
                            onFieldWork = onFieldWork,
                            onRepair = onRepair,
                            onAnomalies = onAnomalies,
                            onUrgent = onUrgent,
                            onInspect = onInspect,
                            onVerify = onVerify,
                            onExample = if (allowExample) ({ showingExample = true }) else null,
                            onBindTag = onBindTag,
                            onScan = if (canScan) ({ scanOwner = session }) else null,
                            onSync = app::scheduleImmediateSync,
                            onLogout = onLogout,
                            onOpenLicenses = { showingLicenses = true },
                        )
                    }

                    offline != null -> {
                        OfflineShell(
                            status = app.statusMessage,
                            onPermit = onPermit,
                            onGate = onGate,
                            onProject = onProject,
                            onProfessional = if (onProject != null) ({ professional = true }) else null,
                            onLearn = { learning = true },
                            onFieldWork = onFieldWork,
                            onRepair = onRepair,
                            onAnomalies = onAnomalies,
                            onUrgent = onUrgent,
                            onInspect = onInspect,
                            onVerify = onVerify,
                            onExample = if (allowExample) ({ showingExample = true }) else null,
                            onLogout = onLogout,
                            onOpenLicenses = { showingLicenses = true },
                        )
                    }

                    registration == null -> {
                        RegistrationShell(
                            trustConfigurationAvailable = app.hasDeploymentTrust(),
                            onScanEnrollmentQr = { scanTarget = ScanTarget.ENROLLMENT },
                            statusMessage = app.statusMessage,
                        )
                    }

                    registration.mode == TerminalMode.SHARED -> {
                        LoginShell(
                            onScanQr = { callback ->
                                loginQrCallback = callback
                                scanTarget = ScanTarget.SHARED_LOGIN
                            },
                            onQrError = app::showStatus,
                            onCardRead = { app.showStatus("IC 卡已读取") },
                            onQuickLogin = onQuickLogin,
                            statusMessage = app.statusMessage,
                        )
                    }

                    else -> {
                        PersonalLoginShell(
                            onLogin = onPersonalLogin,
                            onUnlock = onPersonalUnlock,
                            canUnlock = app.refreshTokenVault.hasToken(),
                            statusMessage = app.statusMessage,
                        )
                    }
                }
                if (registration != null && verifyUser != null && scanTarget == null && !showingLicenses &&
                    app.requiredAppVersion == null
                ) {
                    val page =
                        when {
                            permits -> "app.permit.operation"
                            atGate -> "app.contractor.gate"
                            professional -> "app.specialty.records"
                            project -> "app.project.progress"
                            learning -> "app.contractor.exam"
                            fieldWork -> "app.field"
                            repairing -> "app.maint.repair"
                            urgent != null -> "app.hazard"
                            inspecting != null -> "app.inspection.execute"
                            verifying -> "app.verify"
                            scanOwner != null -> "app.scan"
                            else -> "app.home"
                        }
                    key(page, session, registration, verifyUser) {
                        Box(Modifier.align(Alignment.TopEnd).padding(12.dp)) {
                            ScreenHelp(app, registration, session, verifyUser, page)
                        }
                    }
                }
                if (!showingLicenses && scanTarget == null && registration != null && session == null && offline == null) {
                    Button(
                        onClick = { showingLicenses = true },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                    ) { Text("开源许可") }
                }
            }
        }
    }
}

@Composable
internal fun QrScanScreen(
    onCancel: () -> Unit,
    onError: (String) -> Unit,
    onPayload: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("扫描 EAM 二维码", style = MaterialTheme.typography.titleLarge)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            CameraPermissionGate {
                CameraQrScanner(onPayload = onPayload, onError = onError)
            }
        }
        Button(onClick = onCancel, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("取消扫码") }
    }
}

@Composable
private fun DashboardShell(
    userMode: String,
    lastSyncAt: String,
    status: String?,
    minimumVersion: String?,
    onPermit: (() -> Unit)?,
    onGate: (() -> Unit)?,
    onProject: (() -> Unit)?,
    onProfessional: (() -> Unit)?,
    onLearn: () -> Unit,
    onFieldWork: (() -> Unit)?,
    onRepair: (() -> Unit)?,
    onAnomalies: (() -> Unit)?,
    onUrgent: (() -> Unit)?,
    onInspect: (() -> Unit)?,
    onVerify: (() -> Unit)?,
    onExample: (() -> Unit)?,
    onBindTag: (() -> Unit)?,
    onScan: (() -> Unit)?,
    onSync: () -> Unit,
    onLogout: () -> Unit,
    onOpenLicenses: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("EAM 平台终端", style = MaterialTheme.typography.headlineMedium)
        Text("终端模式：$userMode")
        Text("当前会话：已认证")
        Text("最后同步：$lastSyncAt")
        status?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        minimumVersion?.let { Text("请升级到 $it 或更高版本；升级信息暂不可用", color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.weight(1f))
        if (onPermit != null) AssetScanButton("作业许可、现场公示与专业联系单", onPermit)
        if (onGate != null) AssetScanButton("出入核验与进出登记", onGate)
        if (onProfessional != null) AssetScanButton("合规任务、专业检测与焊接", onProfessional)
        if (onProject != null) AssetScanButton("工程进度、交底、盲板与审查", onProject)
        AssetScanButton("学习、考试与人员建档", onLearn)
        if (onUrgent != null) AssetScanButton("紧急异常上报", onUrgent)
        if (onFieldWork != null) AssetScanButton("启停切换、专项特护与隐患整改", onFieldWork)
        if (onRepair != null) AssetScanButton("报修与我的工单", onRepair)
        if (onAnomalies != null) AssetScanButton("巡检异常与复查", onAnomalies)
        if (onInspect != null) AssetScanButton("本班巡检与点检", onInspect)
        if (onBindTag != null) AssetScanButton("管理巡检点 NFC 标签", onBindTag)
        if (onScan != null) AssetScanButton("扫码查设备", onScan)
        if (onVerify != null) AssetScanButton("现场核对", onVerify)
        if (onExample != null) {
            Button(onClick = onExample, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("本机记录与上传") }
        }
        Button(onClick = onSync, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("立即同步") }
        Button(onClick = onOpenLicenses, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("开源许可") }
        Button(onClick = onLogout, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("退出登录") }
    }
}

@Composable
private fun OfflineShell(
    status: String?,
    onPermit: (() -> Unit)?,
    onGate: (() -> Unit)?,
    onProject: (() -> Unit)?,
    onProfessional: (() -> Unit)?,
    onLearn: () -> Unit,
    onFieldWork: (() -> Unit)?,
    onRepair: (() -> Unit)?,
    onAnomalies: (() -> Unit)?,
    onUrgent: (() -> Unit)?,
    onInspect: (() -> Unit)?,
    onVerify: (() -> Unit)?,
    onExample: (() -> Unit)?,
    onLogout: () -> Unit,
    onOpenLicenses: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("EAM 离线终端", style = MaterialTheme.typography.headlineMedium)
        if (onPermit != null) AssetScanButton("作业许可、现场公示与专业联系单", onPermit)
        if (onGate != null) AssetScanButton("出入核验与进出登记", onGate)
        if (onProfessional != null) AssetScanButton("合规任务、专业检测与焊接", onProfessional)
        if (onProject != null) AssetScanButton("工程进度、交底、盲板与审查", onProject)
        AssetScanButton("学习、考试与人员建档", onLearn)
        if (onUrgent != null) AssetScanButton("紧急异常 · 仅本机，须电话通知", onUrgent)
        if (onFieldWork != null) AssetScanButton("隐患随手拍 · 仅存采集稿", onFieldWork)
        if (onRepair != null) AssetScanButton("报修 · 仅存本机采集稿", onRepair)
        if (onAnomalies != null) AssetScanButton("巡检异常 · 下发资料与本机采集稿", onAnomalies)
        if (onInspect != null) AssetScanButton("本班巡检 · 仅存采集稿", onInspect)
        if (onVerify == null && onInspect == null && onAnomalies == null && onRepair == null && onFieldWork == null) {
            Text(OFFLINE_NOTE)
        } else if (onVerify != null) {
            Text("仅能继续上次已核实的对象。草稿和照片只保存在本机。")
            AssetScanButton("继续现场核对", onVerify)
        }
        if (onExample != null) Text("新单据和照片先保存在本机。联网后请本人确认上传。")
        status?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (onExample != null) {
            Button(onClick = onExample, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("离线填单与本机记录") }
        }
        Button(onClick = onOpenLicenses, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("开源许可") }
        Button(onClick = onLogout, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("退出离线登录") }
    }
}

private enum class ScanTarget { ENROLLMENT, SHARED_LOGIN }

private fun formatInstant(value: java.time.Instant): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault()).format(value)

package com.plant.eam.app

import android.app.Application
import android.content.Intent
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.database.FileUploadEntity
import com.plant.eam.app.database.RoomOfflineLoginAttemptStore
import com.plant.eam.app.feature.inspection.data.ANOMALY_RIGHTS
import com.plant.eam.app.feature.inspection.data.FIELD_RIGHTS
import com.plant.eam.app.feature.inspection.data.HAZARD_REPORT
import com.plant.eam.app.feature.inspection.data.InspectionAccess
import com.plant.eam.app.feature.inspection.data.InspectionPacket
import com.plant.eam.app.feature.inspection.data.InspectionStore
import com.plant.eam.app.feature.inspection.data.InspectionTicket
import com.plant.eam.app.feature.inspection.data.InspectionWindow
import com.plant.eam.app.feature.inspection.data.LUBE_EXECUTE
import com.plant.eam.app.feature.inspection.data.RUN_RECORD
import com.plant.eam.app.feature.inspection.data.RoomInspectionRows
import com.plant.eam.app.feature.inspection.data.WORK_CREATE
import com.plant.eam.app.feature.inspection.data.WORK_EXECUTE
import com.plant.eam.app.feature.inspection.data.WORK_RIGHTS
import com.plant.eam.app.feature.inspection.data.inspectionPackets
import com.plant.eam.app.feature.scan.data.AssetScanRepository
import com.plant.eam.app.feature.verify.data.RoomVerificationRows
import com.plant.eam.app.feature.verify.data.VerificationAccess
import com.plant.eam.app.feature.verify.data.VerificationStore
import com.plant.eam.app.feature.verify.data.verificationSnapshot
import com.plant.eam.app.generated.model.SyncDeviceStatusRequest
import com.plant.eam.app.network.AppApiBundle
import com.plant.eam.app.network.AppApiFactory
import com.plant.eam.app.network.DeploymentTrustConfigProvider
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.notify.EamMessagingService
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.AndroidTerminalKeyMaterialPort
import com.plant.eam.app.security.Argon2idPhcVerifier
import com.plant.eam.app.security.BiometricRefreshTokenVault
import com.plant.eam.app.security.DeviceMode
import com.plant.eam.app.security.EnrollmentTrustPolicy
import com.plant.eam.app.security.InMemoryMobileSessionStore
import com.plant.eam.app.security.MonotonicClock
import com.plant.eam.app.security.OfflineCredentialSnapshot
import com.plant.eam.app.security.OfflineLoginService
import com.plant.eam.app.security.OfflineMedium
import com.plant.eam.app.security.RemoteWipeCoordinator
import com.plant.eam.app.security.RemoteWipePort
import com.plant.eam.app.security.SharedPreferencesTerminalRegistrationStore
import com.plant.eam.app.security.SharedSessionIdleTimer
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.app.security.TerminalRegistrationStore
import com.plant.eam.app.sync.ApiFileUploadUploader
import com.plant.eam.app.sync.FileUploadQueueProcessor
import com.plant.eam.app.sync.MinimumAppVersionException
import com.plant.eam.app.sync.MobileSyncOutcome
import com.plant.eam.app.sync.MobileSyncRuntimeOwner
import com.plant.eam.app.sync.NotificationReconnectCoordinator
import com.plant.eam.app.sync.OperationQueue
import com.plant.eam.app.sync.PendingFileUploader
import com.plant.eam.app.sync.RetrofitMobileSyncGateway
import com.plant.eam.app.sync.RoomDatasetPageStore
import com.plant.eam.app.sync.RoomFileUploadProgressStore
import com.plant.eam.app.sync.RoomFileUploadQueuePort
import com.plant.eam.app.sync.RoomNotificationInboxStore
import com.plant.eam.app.sync.RoomOfflineCredentialSnapshotStore
import com.plant.eam.app.sync.RoomOperationQueueStore
import com.plant.eam.app.sync.SyncPullClient
import com.plant.eam.app.sync.SyncPushClient
import com.plant.eam.app.sync.SyncWorkSchedule
import com.plant.eam.app.sync.UuidV7Generator
import com.plant.eam.app.sync.WorkManagerPersistentSyncTaskQueue
import com.plant.eam.app.sync.WorkOrderOperation
import com.plant.eam.app.sync.enqueueWork
import com.plant.eam.app.terminal.TerminalAuthenticationRepository
import com.plant.eam.app.terminal.TerminalEnrollmentRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** App 组合根：仅通过生成的 mAPI、已登记终端和 SQLCipher 本地存储接入平台。 */
class EamApplication :
    Application(),
    MobileSyncRuntimeOwner {
    internal val clock: Clock = Clock.systemUTC()
    private val monotonicClock = MonotonicClock { SystemClock.elapsedRealtime() }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val apiFactory = AppApiFactory()
    private val keyMaterial = AndroidTerminalKeyMaterialPort()
    private val appPreferences by lazy { getSharedPreferences(APP_PREFERENCES, MODE_PRIVATE) }
    private val registrations: TerminalRegistrationStore by lazy { SharedPreferencesTerminalRegistrationStore(this) }
    private val sessions by lazy { InMemoryMobileSessionStore(clock, monotonicClock) }
    val refreshTokenVault: BiometricRefreshTokenVault by lazy { BiometricRefreshTokenVault(this) }
    private val syncQueue by lazy { WorkManagerPersistentSyncTaskQueue(this) }
    private val syncSchedule by lazy { SyncWorkSchedule(syncQueue) }
    private var previouslyAuthenticated = false
    private var exampleSession by mutableStateOf(WeakReference<ActiveMobileSession>(null))
    private var verificationSession by mutableStateOf(WeakReference<ActiveMobileSession>(null))
    private var verificationRights by mutableStateOf(emptySet<String>())

    private class InspectionGrant(
        session: ActiveMobileSession,
        val registration: TerminalRegistration,
    ) {
        val session = WeakReference(session)

        @Volatile
        var ready = false
    }

    @Volatile
    private var inspectionGrant: InspectionGrant? = null
    internal var inspectionTicket by mutableStateOf<InspectionTicket?>(null)
        private set

    private data class OfflineVerification(
        val registration: TerminalRegistration,
        val from: Instant,
        val until: Instant,
    )

    private var offlineVerification by mutableStateOf<OfflineVerification?>(null)
    private var offlineIdleTimer: SharedSessionIdleTimer? = null
    private var idleExpiryRunnable: Runnable? = null

    var stateRevision by mutableIntStateOf(0)
        private set
    var statusMessage by mutableStateOf<String?>(null)
        private set
    var requiredAppVersion by mutableStateOf<String?>(null)
        private set
    private var activeOfflineUserId by mutableStateOf<UUID?>(null)
    val offlineUserId: UUID?
        get() {
            val userId = activeOfflineUserId ?: return null
            if (offlineIdleTimer?.isExpired() != true) return userId
            mainHandler.post { expireOfflineSessionIfNeeded() }
            return null
        }

    val terminalRegistration: TerminalRegistration?
        get() = registrations.load()

    val lastSuccessfulSync: Instant?
        get() = appPreferences.getString(LAST_SYNC_AT, null)?.let { runCatching { Instant.parse(it) }.getOrNull() }

    override fun onCreate() {
        super.onCreate()
        if (isRemoteWipePending()) syncQueue.enqueueImmediate()
    }

    fun activeSession(): ActiveMobileSession? {
        val active = sessions.active()
        if (active != null) {
            previouslyAuthenticated = true
            return active
        }
        if (previouslyAuthenticated) onSessionExpired()
        return null
    }

    fun recordUserActivity() {
        sessions.recordActivity()
        if (activeOfflineUserId != null) offlineIdleTimer?.recordActivity()
        scheduleIdleExpiry()
    }

    fun hasDeploymentTrust(): Boolean =
        runCatching {
            val trust = DeploymentTrustConfigProvider.load(this, BuildConfig.EAM_API_ORIGIN)
            EnrollmentTrustPolicy(trust)
        }.isSuccess

    fun enrollmentRepository(): TerminalEnrollmentRepository {
        val bundle = apiFactory.forEnrollment(this)
        val trust = DeploymentTrustConfigProvider.load(this, BuildConfig.EAM_API_ORIGIN)
        return TerminalEnrollmentRepository(EnrollmentTrustPolicy(trust), bundle.devices, keyMaterial, registrations, clock)
    }

    fun authenticationRepository(): TerminalAuthenticationRepository {
        val registration = requireNotNull(registrations.load()) { "终端尚未注册" }
        val bundle = registeredApi(registration)
        return TerminalAuthenticationRepository(bundle.auth, registrations, sessions, clock)
    }

    suspend fun enrollTerminal(qrPayload: String): TerminalRegistration {
        val result =
            enrollmentRepository().enroll(
                qrPayload = qrPayload,
                model = Build.MODEL.take(100),
                androidVersion = Build.VERSION.RELEASE.take(20),
                nfcSupported = NfcAdapter.getDefaultAdapter(this) != null,
            )
        updateState("终端注册完成")
        return result
    }

    fun completeOnlineLogin() {
        clearOfflineSession(reschedule = false)
        requiredAppVersion = null
        previouslyAuthenticated = true
        scheduleIdleExpiry()
        updateState("已登录，正在同步")
        syncSchedule.triggerImmediately()
        startMessagingService()
    }

    fun completeOfflineLogin(
        medium: OfflineMedium,
        pin: String,
    ): UUID {
        val registration = requireNotNull(registrations.load()) { "终端尚未注册" }
        check(registration.mode == TerminalMode.SHARED) { "离线登录仅允许共用终端" }
        val dao = EamDatabase.get(this).credentialDao()
        val snapshot = requireNotNull(RoomOfflineCredentialSnapshotStore(dao).load()) { "尚無已同步的离线凭据" }
        val service =
            OfflineLoginService(
                Argon2idPhcVerifier(),
                RoomOfflineLoginAttemptStore(dao, clock),
                clock,
                maximumFailures = 5,
                lockDuration = Duration.ofMinutes(15),
            )
        val subject = service.authenticate(snapshot, medium, pin, DeviceMode.SHARED)
        sessions.clear()
        previouslyAuthenticated = false
        clearOfflineSession(reschedule = false)
        activeOfflineUserId = subject.userId
        offlineIdleTimer =
            SharedSessionIdleTimer(
                Duration.ofSeconds(requireNotNull(snapshot.sharedSessionIdleSeconds)),
                monotonicClock,
            ).also(SharedSessionIdleTimer::authenticated)
        val epoch = snapshot.verificationSnapshot(subject.userId, clock.instant())
        if (epoch != null && registration.deviceKind in setOf("EX_PHONE", "EX_PAD")) {
            val checkLogin = offlineGuard(subject.userId, registration)
            val owner = inspectionOwner(subject.userId, registration)
            val cached = RoomInspectionRows(EamDatabase.get(this), owner, clock, checkLogin)
            val held = runCatching { cached.snapshotRights(epoch) }.getOrDefault(emptySet())
            if (held.isNotEmpty() && checkLogin()) {
                val userId = subject.userId
                val from = snapshot.synchronizedAt
                val expires = minOf(snapshot.validUntil, snapshot.credentials.single { it.userId == userId }.expiresAt)
                inspectionTicket =
                    InspectionTicket(
                        userId,
                        registration,
                        InspectionAccess.EXECUTE in held,
                        false,
                        from,
                        epoch,
                        held.intersect(ANOMALY_RIGHTS),
                        held.intersect(WORK_RIGHTS),
                        held.intersect(setOf(HAZARD_REPORT, LUBE_EXECUTE)),
                    ) {
                        val now = clock.instant()
                        checkLogin() && now >= from && now < expires
                    }
            }
            val available =
                runCatching {
                    val store = verificationStore(subject.userId, registration, checkLogin)
                    val form = store.resume(epoch) ?: return@runCatching false
                    store.records().none { it.form == form && it.attempt != null }
                }.getOrDefault(false)
            if (available && checkLogin()) {
                offlineVerification = OfflineVerification(registration, snapshot.synchronizedAt, snapshot.validUntil)
            }
        }
        scheduleIdleExpiry()
        syncQueue.cancel()
        stopMessagingService()
        updateState(
            when {
                offlineVerification != null -> "已离线登录，核对草稿不会自动上传"
                exampleAvailable(registration) -> "已离线登录，示例单据不会自动上传"
                else -> "离线登录：仅显示本地已下载数据，等待联网"
            },
        )
        return subject.userId
    }

    fun activeOfflineSnapshot(): OfflineCredentialSnapshot? =
        RoomOfflineCredentialSnapshotStore(EamDatabase.get(this).credentialDao()).load()

    internal fun offlineGuard(
        user: UUID,
        registration: TerminalRegistration,
    ): () -> Boolean {
        val opened = offlineIdleTimer
        return {
            opened != null && opened === offlineIdleTimer && offlineUserId == user &&
                registrations.load() == registration && clock.instant() < registration.notAfter &&
                !isRemoteWipePending() && requiredAppVersion == null && sessions.active() == null
        }
    }

    internal fun canOpenExample(
        session: ActiveMobileSession,
        registration: TerminalRegistration,
    ): Boolean =
        exampleAvailable(registration) && session.mode == TerminalMode.SHARED && exampleSession.get() === session &&
            sessions.active() === session && registrations.load() == registration && clock.instant() < registration.notAfter &&
            !isRemoteWipePending() && requiredAppVersion == null

    internal fun canScanAsset(
        session: ActiveMobileSession,
        registration: TerminalRegistration,
    ): Boolean = activeTerminal(session, registration) && requiredAppVersion == null

    private fun activeTerminal(
        session: ActiveMobileSession,
        registration: TerminalRegistration,
    ): Boolean =
        session.mode == registration.mode && sessions.active() === session && registrations.load() == registration &&
            clock.instant() < registration.notAfter && !isRemoteWipePending()

    internal fun canVerify(
        session: ActiveMobileSession,
        registration: TerminalRegistration,
    ): Boolean =
        verificationSession.get() === session &&
            VerificationAccess.allowed(registration.deviceKind, registration.mode, true, verificationRights) &&
            canScanAsset(session, registration)

    internal fun canContinueVerification(
        user: UUID,
        registration: TerminalRegistration,
    ): Boolean {
        val grant = offlineVerification ?: return false
        val now = clock.instant()
        return grant.registration == registration && now >= grant.from && now < grant.until && offlineGuard(user, registration)()
    }

    internal fun verificationGuard(
        session: ActiveMobileSession?,
        user: UUID,
        registration: TerminalRegistration,
    ): () -> Boolean {
        if (session == null) {
            val login = offlineGuard(user, registration)
            return { login() && canContinueVerification(user, registration) }
        }
        val grant = verificationSession
        return { session.userId == user && verificationSession === grant && canVerify(session, registration) }
    }

    internal fun verificationStore(
        user: UUID,
        registration: TerminalRegistration,
        current: () -> Boolean,
    ) = VerificationStore(RoomVerificationRows(EamDatabase.get(this)), queueOwner(user, registration), clock, current)

    internal fun learningApi(
        session: ActiveMobileSession,
        registration: TerminalRegistration,
    ): AppApiBundle =
        apiFactory.forRegisteredTerminal(this, registration) {
            if (!activeTerminal(session, registration) || requiredAppVersion != null) throw IOException("学习会话已变化")
            session.accessToken
        }

    internal fun verificationApi(
        session: ActiveMobileSession,
        registration: TerminalRegistration,
        current: () -> Boolean,
    ): AppApiBundle =
        apiFactory.forRegisteredTerminal(this, registration) {
            if (!current() || !canVerify(session, registration)) throw IOException("现场核对会话已变化")
            session.accessToken
        }

    internal fun assetScanRepository(
        session: ActiveMobileSession,
        registration: TerminalRegistration,
    ): AssetScanRepository =
        AssetScanRepository {
            withContext(Dispatchers.IO) {
                apiFactory
                    .forRegisteredTerminal(this@EamApplication, registration) {
                        // 不允许迟到的旧请求借用接班人的令牌或退回纯终端请求。
                        if (!canScanAsset(session, registration)) throw IOException("扫码会话已变化")
                        session.accessToken
                    }.assetScan
            }
        }

    internal fun sessionRemainingMillis() = sessions.nextExpiryDelayMillis() ?: offlineIdleTimer?.remainingMillis()

    fun scheduleImmediateSync() {
        if (activeSession() != null) syncSchedule.triggerImmediately()
    }

    suspend fun logout() {
        val session = activeSession()
        val registration = registrations.load()
        if (session != null && registration != null) {
            try {
                val api = registeredApi(registration)
                val response = api.auth.logout()
                if (!response.isSuccessful) {
                    throw MobileHttpResponseException.fromResponse(response.code(), "退出登录", response.errorBody())
                }
            } catch (exception: MobileHttpResponseException) {
                if (exception.requiresRemoteWipe) {
                    markRemoteWipePending()
                    runRemoteWipe()
                    return
                }
            } catch (_: IOException) {
                // 本地退出仍完成；网络不可用时不保留当前访问会话。
            } catch (_: Exception) {
                // 本地退出仍完成；不将认证材料或服务端正文写入日志。
            }
        }
        clearActiveSession(clearPersonalRefreshToken = registration?.mode == TerminalMode.PERSONAL)
        updateState("已退出登录，待传队列仍保留")
    }

    fun clearSessionAfterBiometricFailure() {
        clearActiveSession(clearPersonalRefreshToken = false)
        updateState("设备认证未完成，请重新登录")
    }

    fun abandonPersonalSession() {
        clearActiveSession(clearPersonalRefreshToken = true)
        updateState("个人终端会话未能安全保存，请重新登录")
    }

    fun showStatus(message: String?) = updateState(message)

    fun handleInteractiveHttpFailure(exception: MobileHttpResponseException): Boolean {
        if (!exception.requiresRemoteWipe) return false
        return try {
            markRemoteWipePending()
            runRemoteWipe()
            true
        } catch (_: Exception) {
            updateState("远程清除尚未完成；本地待清理状态已保留")
            true
        }
    }

    fun finishPersonalRefreshTokenSave(saveSucceeded: Boolean) {
        if (saveSucceeded) {
            updateState("个人终端会话已安全保存")
        } else {
            clearActiveSession(clearPersonalRefreshToken = true)
            updateState("未能安全保存个人会话，请重新登录")
        }
    }

    // 表单打开时的身份只用于核对。队列归属一律取当前会话和登记，沿用同步任务的隔离仓。
    fun enqueueWorkOrder(
        expectedUser: UUID,
        expectedDevice: String,
        operation: WorkOrderOperation,
        prerequisiteOpId: UUID? = null,
    ): UUID {
        val user = requireNotNull(activeSession()?.userId ?: offlineUserId) { "请先登录" }
        val registration = requireNotNull(registrations.load())
        check(user == expectedUser && registration.deviceNo == expectedDevice) { "会话已变化，请重新打开工单" }
        val owner = queueOwner(user, registration)
        val queue = OperationQueue(RoomOperationQueueStore(EamDatabase.get(this).operationDao(), owner), clock)
        check(!isRemoteWipePending() && requiredAppVersion == null) { "请先处理终端状态" }
        check((activeSession()?.userId ?: offlineUserId) == user && registrations.load()?.deviceNo == registration.deviceNo) {
            "会话已变化，未加入待传队列"
        }
        return queue.enqueueWork(operation, clock.instant(), prerequisiteOpId).opId
    }

    fun enqueueFileForUpload(
        file: File,
        category: String,
    ): UUID {
        val user = requireNotNull(activeSession()?.userId ?: offlineUserId) { "请先登录" }
        val registration = requireNotNull(registrations.load())
        val owner = queueOwner(user, registration)
        require(category.isNotBlank()) { "文件分类必须由业务调用方提供" }
        val root = File(filesDir, PHOTO_QUEUE_DIRECTORY).canonicalFile
        val source = file.canonicalFile
        require(source.toPath().startsWith(root.toPath()) && source != root) { "待传文件必须位于 App 图片队列目录" }
        require(!Files.isSymbolicLink(source.toPath()) && source.isFile) { "待传文件不存在或不是普通文件" }
        val digest =
            FileInputStream(source).use { input ->
                val sha = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    sha.update(buffer, 0, read)
                }
                sha.digest().joinToString("") { "%02x".format(it) }
            }
        val id = UuidV7Generator.generate(clock.instant())
        check((activeSession()?.userId ?: offlineUserId) == user && registrations.load()?.deviceNo == registration.deviceNo) {
            "会话已变化，未加入待传队列"
        }
        EamDatabase.get(this).fileUploadDao().insert(
            FileUploadEntity(id.toString(), source.path, digest, source.length(), category, ownerKey = owner),
        )
        updateState("文件已加入待传队列")
        return id
    }

    private fun queueOwner(
        user: UUID,
        registration: TerminalRegistration,
    ): String {
        require(registration.deviceNo.isNotBlank())
        return user.toString() + "|" + registration.deviceNo
    }

    private fun inspectionOwner(
        user: UUID,
        registration: TerminalRegistration,
    ) = queueOwner(user, registration) + "|" + registration.deviceKind + "|" + registration.mode.name

    internal fun inspectionStore(
        ticket: InspectionTicket,
        current: () -> Boolean,
    ) = InspectionStore(
        RoomVerificationRows(EamDatabase.get(this)),
        inspectionOwner(ticket.user, ticket.registration),
        clock,
        current,
    )

    internal fun inspectionApi(
        ticket: InspectionTicket,
        current: () -> Boolean,
    ): AppApiBundle {
        val original = checkNotNull(inspectionGrant?.session?.get())
        check(ticket.epoch == null && ticket.user == original.userId && inspectionTicket === ticket && current())
        return apiFactory.forRegisteredTerminal(this, ticket.registration) {
            if (!current() || inspectionTicket !== ticket || !activeTerminal(original, ticket.registration)) {
                throw IOException("巡检会话已变化")
            }
            original.accessToken
        }
    }

    internal fun revokeInspection(ticket: InspectionTicket) {
        if (inspectionTicket !== ticket) return
        val rows =
            RoomInspectionRows(EamDatabase.get(this), inspectionOwner(ticket.user, ticket.registration), clock) {
                inspectionTicket === ticket && ticket.valid()
            }
        try {
            rows.authorizeSnapshot("")
        } finally {
            if (inspectionTicket === ticket) {
                inspectionGrant?.ready = false
                inspectionTicket = null
                updateState("巡检权限、窗口或实物已变化，请重新同步核对")
            }
        }
    }

    private fun inspectionRows(
        grant: InspectionGrant,
        session: ActiveMobileSession,
        database: EamDatabase,
    ): RoomInspectionRows? {
        val registration = grant.registration
        if (registration.deviceKind != "EX_PHONE" &&
            !(registration.deviceKind == "EX_PAD" && registration.mode == TerminalMode.SHARED)
        ) {
            return null
        }
        val owner = inspectionOwner(session.userId, registration)
        return RoomInspectionRows(database, owner, clock) {
            inspectionGrant === grant && grant.session.get() === session && activeTerminal(session, registration)
        }
    }

    // IO 线程取本人原机完整窗口。在线须本次登录重新核权，共用终端离线须精确匹配下载凭据快照。
    internal fun currentInspectionPackets(): List<InspectionPacket> {
        val ticket = inspectionTicket
        if (ticket != null && ticket.epoch != null) {
            val owner = inspectionOwner(ticket.user, ticket.registration)
            val cached = RoomInspectionRows(EamDatabase.get(this), owner, clock) { inspectionTicket === ticket && ticket.valid() }
            check(cached.hasSnapshot(ticket.epoch))
            return inspectionPackets(cached.read()).also { check(cached.hasSnapshot(ticket.epoch)) }
        }
        val grant = inspectionGrant?.takeIf { it.ready } ?: return emptyList()
        val session = grant.session.get() ?: return emptyList()
        if (!activeTerminal(session, grant.registration) || requiredAppVersion != null) return emptyList()
        val rows = inspectionRows(grant, session, EamDatabase.get(this)) ?: return emptyList()
        val packets = inspectionPackets(rows.read())
        return if (inspectionGrant === grant && activeTerminal(session, grant.registration) && requiredAppVersion == null) {
            packets
        } else {
            emptyList()
        }
    }

    override fun runMobileSync(): MobileSyncOutcome {
        if (isRemoteWipePending()) return runRemoteWipe()
        return try {
            val registration = registrations.load() ?: return MobileSyncOutcome.WAITING_FOR_AUTHENTICATION
            val session = activeSession() ?: return MobileSyncOutcome.WAITING_FOR_AUTHENTICATION
            check(session.mode == registration.mode) { "本地会话与终端登记模式不一致" }
            inspectionTicket = null
            inspectionGrant = null
            val owner = queueOwner(session.userId, registration)
            val api =
                apiFactory.forRegisteredTerminal(this, registration) {
                    val current = activeSession()
                    check(current == session && registrations.load()?.deviceNo == registration.deviceNo) { "同步会话已变化，保留原队列" }
                    session.accessToken
                }
            val enrollment = enrollmentRepositoryFor(api, registration)
            val renewed = runBlocking(Dispatchers.IO) { enrollment.renewIfDue() } ?: registration
            check(renewed.deviceKind == registration.deviceKind && activeTerminal(session, renewed)) {
                "续期后终端登记或会话已变化，请重新登录"
            }
            val grant = InspectionGrant(session, renewed)
            inspectionGrant = grant

            val database = EamDatabase.get(this)
            val files = database.fileUploadDao()
            val fileProgress = RoomFileUploadProgressStore(files, owner)
            val fileUploader = ApiFileUploadUploader(api.files, fileProgress, File(filesDir, PHOTO_QUEUE_DIRECTORY))
            FileUploadQueueProcessor(
                RoomFileUploadQueuePort(files, owner),
                PendingFileUploader { task -> fileUploader.upload(task.fileId, File(task.localPath), task.category) },
                clock,
            ).processPending()

            val gateway = RetrofitMobileSyncGateway(api.sync)
            val window =
                exampleWindow(registration, session.userId, database, clock) {
                    !isRemoteWipePending() && sessions.active() == session &&
                        registrations.load()?.deviceNo == registration.deviceNo
                }
            val inspection =
                InspectionWindow(
                    ScopedPullGateway(gateway, window),
                    inspectionRows(grant, session, database),
                ) {
                    inspectionGrant === grant && activeTerminal(session, renewed)
                }
            val pull =
                SyncPullClient(
                    inspection,
                    RoomDatasetPageStore(database.datasetDao(), clock),
                    RoomOfflineCredentialSnapshotStore(database.credentialDao()),
                    BuildConfig.VERSION_NAME,
                    registration.mode,
                ).synchronize()
            val activeRegistration = registrations.load()
            if (activeRegistration != null &&
                sessions.active() === session &&
                activeRegistration.deviceNo == registration.deviceNo &&
                !isRemoteWipePending()
            ) {
                if (activeRegistration.deviceKind in setOf("EX_PAD", "EX_PHONE") && requiredAppVersion == null) {
                    val gate =
                        com.plant.eam.app.feature.gate
                            .GateStore(this, activeRegistration, session, session.userId)
                    if (gate.active()) {
                        if (pull.modules["contractor"] == true && "contractor:gate:operate" in pull.permissions) {
                            runBlocking(Dispatchers.IO) { gate.synchronize() }
                        } else {
                            gate.revoke()
                        }
                    }
                }
                val rights = pull.permissions.filter { it.startsWith("asset:") }.toSet()
                val enabled = pull.modules["asset"] == true
                val permitted = VerificationAccess.allowed(activeRegistration.deviceKind, activeRegistration.mode, enabled, rights)
                val allowedSession = session.takeIf { permitted }
                if (verificationSession.get() !== allowedSession || verificationRights != rights) {
                    verificationRights = rights
                    verificationSession = WeakReference(allowedSession)
                }
            }
            if (window != null && sessions.active() === session && registrations.load() == registration) {
                exampleSession = WeakReference(session.takeIf { pull.modules["demo"] == true && "demo:request:create" in pull.permissions })
            }
            if (requiredAppVersion != null) requiredAppVersion = null
            grant.ready =
                inspection.delivered && inspectionGrant === grant && activeTerminal(session, renewed) &&
                pull.modules["inspection"] == true && "inspection:task:execute" in pull.permissions
            val manage = pull.modules["inspection"] == true && InspectionAccess.MANAGE in pull.permissions
            val anomalies = if (pull.modules["inspection"] == true) pull.permissions.intersect(ANOMALY_RIGHTS) else emptySet()
            val repairs = if (pull.modules["maint"] == true) pull.permissions.intersect(WORK_RIGHTS) else emptySet()
            val fieldRights =
                pull.permissions
                    .intersect(FIELD_RIGHTS)
                    .filter {
                        pull.modules[it.substringBefore(':')] == true &&
                            (it != RUN_RECORD || InspectionAccess.canRecordRun(pull.permissions.toSet()))
                    }.toSet()
            if ((grant.ready || manage || anomalies.isNotEmpty() || repairs.isNotEmpty() || fieldRights.isNotEmpty()) &&
                InspectionAccess.controlled(renewed.deviceKind, renewed.mode)
            ) {
                val epoch =
                    if ((
                            grant.ready || anomalies.isNotEmpty() || WORK_CREATE in repairs || WORK_EXECUTE in repairs ||
                                HAZARD_REPORT in fieldRights ||
                                LUBE_EXECUTE in fieldRights
                        ) &&
                        renewed.mode == TerminalMode.SHARED
                    ) {
                        activeOfflineSnapshot()?.verificationSnapshot(session.userId, clock.instant())
                    } else {
                        null
                    }
                val snapshotRights =
                    (if (grant.ready) anomalies + InspectionAccess.EXECUTE else anomalies) +
                        repairs.intersect(setOf(WORK_CREATE, WORK_EXECUTE)) + fieldRights.intersect(setOf(HAZARD_REPORT, LUBE_EXECUTE))
                if (epoch != null) inspectionRows(grant, session, database)?.authorizeSnapshot(epoch, snapshotRights)
                val ticket =
                    InspectionTicket(
                        session.userId,
                        renewed,
                        grant.ready,
                        manage,
                        java.time.OffsetDateTime
                            .parse(pull.serverTime)
                            .toInstant(),
                        null,
                        anomalies,
                        repairs,
                        fieldRights,
                    ) {
                        inspectionGrant === grant && grant.session.get() === session &&
                            activeTerminal(session, renewed) && requiredAppVersion == null
                    }
                if (ticket.valid()) inspectionTicket = ticket
            }
            val queue = OperationQueue(RoomOperationQueueStore(database.operationDao(), owner), clock)
            SyncPushClient(gateway, queue) { fileIds ->
                fileIds.all { fileId -> runCatching { files.get(owner, fileId)?.status == "UPLOADED" }.getOrDefault(false) }
            }.pushNextBatch()

            val response =
                runBlocking(Dispatchers.IO) {
                    api.sync.status(
                        SyncDeviceStatusRequest(
                            appVersion = BuildConfig.VERSION_NAME,
                            pendingOps = database.operationDao().pendingCount(owner),
                            pendingFiles = files.pendingCount(owner),
                            conflicts = database.operationDao().conflictCount(owner),
                        ),
                    )
                }
            if (!response.isSuccessful) {
                throw MobileHttpResponseException.fromResponse(response.code(), "同步状态上报", response.errorBody())
            }
            check(appPreferences.edit().putString(LAST_SYNC_AT, clock.instant().toString()).commit()) { "同步时间无法保存" }
            updateState("同步完成；最低版本 ${pull.minAppVersion}")
            MobileSyncOutcome.COMPLETED
        } catch (exception: MinimumAppVersionException) {
            requiredAppVersion = exception.requiredVersion
            updateState("请升级到 ${exception.requiredVersion} 或更高版本；升级信息暂不可用")
            MobileSyncOutcome.BLOCKED
        } catch (exception: MobileHttpResponseException) {
            handleHttpFailure(exception)
        } catch (exception: IOException) {
            updateState("厂内网络暂不可用，待同步数据已保留")
            MobileSyncOutcome.RETRY
        } catch (exception: Exception) {
            updateState(safeMessage(exception))
            MobileSyncOutcome.BLOCKED
        }
    }

    override fun continueMobileSyncAfterSuccess() {
        syncSchedule.afterSuccessfulRun()
    }

    override fun stopMobileSyncUntilLogin() {
        syncQueue.cancel()
    }

    fun triggerNotificationSync() {
        if (activeSession() != null) syncSchedule.triggerImmediately()
    }

    fun registeredApi(registration: TerminalRegistration): AppApiBundle =
        apiFactory.forRegisteredTerminal(this, registration) { activeSession()?.accessToken }

    fun notificationReconnectCoordinator(): NotificationReconnectCoordinator {
        val registration = requireNotNull(registrations.load()) { "终端尚未注册" }
        val session = requireNotNull(activeSession()) { "通知连接缺少已登录用户" }
        val database = EamDatabase.get(this)
        return NotificationReconnectCoordinator(
            object : com.plant.eam.app.sync.NotificationReconnectPort {
                override fun synchronize() {
                    val result = runMobileSync()
                    check(result == MobileSyncOutcome.COMPLETED) { "重新连接前的同步未完成" }
                }

                override fun connect(onMessage: (com.plant.eam.app.sync.NotificationStreamFrame) -> Unit) {
                    // EamMessagingService supplies the authenticated WebSocket transport.
                    notificationFrameReceiver = onMessage
                }

                override fun close() {
                    notificationSocketCloser?.invoke()
                }

                override fun persist(
                    messageId: UUID,
                    recipientUserId: UUID,
                    content: String,
                ) {
                    check(recipientUserId == session.userId) { "通知接收人与当前认证主体不一致" }
                    RoomNotificationInboxStore(database.notificationDao(), clock).persist(messageId, recipientUserId, content)
                    updateState("收到新通知")
                }

                override fun triggerImmediateSync() = triggerNotificationSync()
            },
            session.userId,
            registration.mode,
        )
    }

    @Volatile internal var notificationFrameReceiver: ((com.plant.eam.app.sync.NotificationStreamFrame) -> Unit)? = null

    @Volatile internal var notificationSocketCloser: (() -> Unit)? = null

    fun acceptNotificationFrame(frame: com.plant.eam.app.sync.NotificationStreamFrame) {
        notificationFrameReceiver?.invoke(frame) ?: error("通知 WebSocket 接收器尚未就绪")
    }

    fun requestNotificationSocketClose() {
        notificationSocketCloser?.invoke()
    }

    fun releaseNotificationTransport() {
        notificationFrameReceiver = null
        notificationSocketCloser = null
    }

    internal fun handleHttpFailure(exception: MobileHttpResponseException): MobileSyncOutcome {
        if (exception.requiresRemoteWipe) {
            return try {
                markRemoteWipePending()
                runRemoteWipe()
            } catch (wipeFailure: Exception) {
                updateState("远程清除尚未完成；本地待清理状态已保留")
                if (wipeFailure is IOException) MobileSyncOutcome.RETRY else MobileSyncOutcome.BLOCKED
            }
        }
        if (exception.requiresUpgrade) {
            updateState("请升级到服务端要求的版本；升级信息暂不可用")
            return MobileSyncOutcome.BLOCKED
        }
        if (exception.requiresReauthentication) {
            clearActiveSession(clearPersonalRefreshToken = true)
            updateState("终端或登录会话已失效，请重新认证")
            return MobileSyncOutcome.WAITING_FOR_AUTHENTICATION
        }
        updateState(if (exception.retryableForSync) "服务暂不可用，待同步数据已保留" else exception.message)
        return if (exception.retryableForSync) MobileSyncOutcome.RETRY else MobileSyncOutcome.BLOCKED
    }

    fun handleMobileHttpResponse(
        statusCode: Int,
        action: String,
        errorBody: ResponseBody?,
    ): MobileSyncOutcome = handleHttpFailure(MobileHttpResponseException.fromResponse(statusCode, action, errorBody))

    private fun runRemoteWipe(): MobileSyncOutcome {
        val registration = registrations.load() ?: return MobileSyncOutcome.BLOCKED
        if (isRemoteWipeConfirmed()) {
            removeTerminalIdentity(registration)
            finishRemoteWipe()
            return MobileSyncOutcome.WAITING_FOR_AUTHENTICATION
        }
        val api = apiFactory.forRegisteredTerminal(this, registration) { null }
        val port =
            object : RemoteWipePort {
                override fun clearEncryptedDatabase() = EamDatabase.wipe(this@EamApplication)

                override fun clearFileQueue() = deleteQueuedPhotoFiles()

                override fun clearDeviceCertificate() = removeTerminalIdentity(registration)

                override fun clearTokens() {
                    sessions.clear()
                    clearOfflineSession(reschedule = false)
                    refreshTokenVault.clear()
                    scheduleIdleExpiry()
                }

                override fun confirmWiped() {
                    val response = runBlocking(Dispatchers.IO) { api.devices.confirmWiped() }
                    if (!response.isSuccessful) {
                        throw MobileHttpResponseException.fromResponse(response.code(), "终端清除确认", response.errorBody())
                    }
                    setRemoteWipeConfirmed()
                }
            }
        RemoteWipeCoordinator(port).execute()
        finishRemoteWipe()
        return MobileSyncOutcome.WAITING_FOR_AUTHENTICATION
    }

    private fun removeTerminalIdentity(registration: TerminalRegistration) {
        inspectionTicket = null
        keyMaterial.delete(registration.keyAlias)
        registrations.clear()
    }

    private fun markRemoteWipePending() {
        inspectionTicket = null
        inspectionGrant = null
        check(
            appPreferences
                .edit()
                .putBoolean(REMOTE_WIPE_PENDING, true)
                .putBoolean(REMOTE_WIPE_CONFIRMED, false)
                .commit(),
        ) {
            "远程清除待处理状态无法安全保存"
        }
    }

    private fun setRemoteWipeConfirmed() {
        check(appPreferences.edit().putBoolean(REMOTE_WIPE_CONFIRMED, true).commit()) { "远程清除确认状态无法安全保存" }
    }

    private fun isRemoteWipePending(): Boolean = appPreferences.getBoolean(REMOTE_WIPE_PENDING, false)

    private fun isRemoteWipeConfirmed(): Boolean = appPreferences.getBoolean(REMOTE_WIPE_CONFIRMED, false)

    private fun finishRemoteWipe() {
        check(
            appPreferences
                .edit()
                .remove(REMOTE_WIPE_PENDING)
                .remove(REMOTE_WIPE_CONFIRMED)
                .commit(),
        ) { "远程清除状态无法完成" }
        syncQueue.cancel()
        stopMessagingService()
        previouslyAuthenticated = false
        clearOfflineSession(reschedule = false)
        cancelIdleExpiry()
        updateState("终端本地数据已清除")
    }

    private fun deleteQueuedPhotoFiles() {
        val directory = File(filesDir, PHOTO_QUEUE_DIRECTORY).canonicalFile
        if (!directory.exists()) return
        check(!Files.isSymbolicLink(directory.toPath()) && directory.isDirectory) { "待传图片目录不是安全普通目录" }
        deleteDirectoryContents(directory)
    }

    private fun deleteDirectoryContents(directory: File) {
        val children = directory.listFiles() ?: throw IllegalStateException("待传图片目录无法读取")
        children.forEach { child ->
            if (Files.isSymbolicLink(child.toPath())) {
                check(Files.deleteIfExists(child.toPath())) { "待传图片链接无法清除" }
            } else if (child.isDirectory) {
                deleteDirectoryContents(child)
                check(child.delete() || !child.exists()) { "待传图片子目录无法清除" }
            } else {
                check(child.delete() || !child.exists()) { "待传图片文件无法清除" }
            }
        }
    }

    private fun enrollmentRepositoryFor(
        api: AppApiBundle,
        registration: TerminalRegistration,
    ) = TerminalEnrollmentRepository(
        EnrollmentTrustPolicy(DeploymentTrustConfigProvider.load(this, BuildConfig.EAM_API_ORIGIN)),
        api.devices,
        keyMaterial,
        registrations,
        clock,
        keyAlias = registration.keyAlias,
    )

    private fun handleSessionExpired() {
        inspectionGrant = null
        previouslyAuthenticated = false
        clearOfflineSession(reschedule = false)
        cancelIdleExpiry()
        syncQueue.cancel()
        stopMessagingService()
        updateState("登录会话已退出，待传队列仍保留")
    }

    private fun onSessionExpired() = handleSessionExpired()

    private fun clearActiveSession(clearPersonalRefreshToken: Boolean) {
        inspectionGrant = null
        sessions.clear()
        previouslyAuthenticated = false
        clearOfflineSession(reschedule = false)
        cancelIdleExpiry()
        if (clearPersonalRefreshToken) refreshTokenVault.clear()
        syncQueue.cancel()
        stopMessagingService()
    }

    private fun scheduleIdleExpiry() {
        cancelIdleExpiry()
        val delays =
            listOfNotNull(
                sessions.nextExpiryDelayMillis(),
                if (activeOfflineUserId != null) offlineIdleTimer?.remainingMillis() else null,
            )
        val delayMillis = delays.minOrNull() ?: return
        val task =
            Runnable {
                idleExpiryRunnable = null
                activeSession()
                expireOfflineSessionIfNeeded()
                scheduleIdleExpiry()
            }
        idleExpiryRunnable = task
        mainHandler.postDelayed(task, delayMillis.coerceAtLeast(1))
    }

    private fun expireOfflineSessionIfNeeded() {
        if (activeOfflineUserId == null || offlineIdleTimer?.isExpired() != true) return
        clearOfflineSession(reschedule = false)
        updateState("离线会话已退出，请重新登录")
        scheduleIdleExpiry()
    }

    private fun clearOfflineSession(reschedule: Boolean = true) {
        offlineIdleTimer?.clear()
        offlineIdleTimer = null
        inspectionTicket = null
        offlineVerification = null
        activeOfflineUserId = null
        if (reschedule) scheduleIdleExpiry()
    }

    private fun cancelIdleExpiry() {
        idleExpiryRunnable?.let(mainHandler::removeCallbacks)
        idleExpiryRunnable = null
    }

    private fun startMessagingService() {
        val registration = registrations.load() ?: return
        if (activeSession()?.mode != registration.mode) return
        val intent = Intent(this, EamMessagingService::class.java)
        runCatching { ContextCompat.startForegroundService(this, intent) }
            .onFailure { updateState("后台通知服务无法启动") }
    }

    private fun stopMessagingService() {
        stopService(Intent(this, EamMessagingService::class.java))
    }

    private fun updateState(message: String?) {
        mainHandler.post {
            statusMessage = message
            stateRevision += 1
        }
    }

    private fun safeMessage(exception: Exception): String =
        when (exception) {
            is IOException -> "厂内网络暂不可用，待同步数据已保留"
            is IllegalArgumentException -> exception.message ?: "请求内容无效"
            is IllegalStateException -> exception.message ?: "当前状态不允许此操作"
            else -> "操作失败；本地待传数据已保留"
        }

    private companion object {
        const val APP_PREFERENCES = "eam-app-runtime"
        const val LAST_SYNC_AT = "last-successful-sync-at"
        const val REMOTE_WIPE_PENDING = "remote-wipe-pending"
        const val REMOTE_WIPE_CONFIRMED = "remote-wipe-confirmed"
        const val PHOTO_QUEUE_DIRECTORY = "queued-photos"
    }
}

package com.plant.eam.app.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.plant.eam.app.EamApplication
import com.plant.eam.app.network.DeploymentTrustConfigProvider
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.network.OriginBoundAuthInterceptor
import com.plant.eam.app.network.TrustedHttpClientFactory
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.sync.MobileSyncOutcome
import com.plant.eam.app.sync.NotificationBodyPolicy
import com.plant.eam.app.sync.NotificationStreamFrame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** P4 WebSocket 推送宿主：每次连接前先同步，且只使用当前进程的用户会话。 */
class EamMessagingService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var executor: ExecutorService? = null
    private var socket: WebSocket? = null
    private var reconnectDelaySeconds = INITIAL_RECONNECT_SECONDS

    @Volatile private var stopping = false

    @Volatile private var reconnectScheduled = false

    private val app: EamApplication
        get() = application as EamApplication

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, foregroundNotification())
        executor = Executors.newSingleThreadExecutor()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        executor?.execute(::synchronizeThenConnect)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopping = true
        mainHandler.removeCallbacksAndMessages(null)
        app.requestNotificationSocketClose()
        socket?.close(NORMAL_CLOSE, "service stopped")
        socket = null
        app.releaseNotificationTransport()
        executor?.shutdownNow()
        executor = null
        super.onDestroy()
    }

    private fun synchronizeThenConnect() {
        if (stopping || app.activeSession() == null) {
            stopSelf()
            return
        }
        try {
            val coordinator = app.notificationReconnectCoordinator()
            coordinator.onReconnected()
            openSocket()
        } catch (_: Exception) {
            closeSocket()
            scheduleReconnect()
        }
    }

    private fun openSocket() {
        val registration = requireNotNull(app.terminalRegistration) { "终端尚未注册" }
        val session = requireNotNull(app.activeSession()) { "WebSocket 缺少当前登录用户" }
        val trust = DeploymentTrustConfigProvider.load(this, com.plant.eam.app.BuildConfig.EAM_API_ORIGIN)
        val baseUrl = TrustedHttpClientFactory().trustedBaseUrl(trust.apiOrigin).toHttpUrl()
        val webSocketUrl =
            baseUrl
                .newBuilder()
                .scheme("wss")
                .addPathSegments("mapi/v1/ws")
                .build()
        val httpClient = TrustedHttpClientFactory().create(trust, registration.keyAlias, requireClientCertificate = true)
        val auth = OriginBoundAuthInterceptor(trust.apiOrigin) { app.activeSession()?.accessToken }
        app.notificationSocketCloser = { closeSocket() }
        val request =
            auth.prepare(
                Request
                    .Builder()
                    .url(webSocketUrl)
                    .get()
                    .build(),
            )
        socket = httpClient.newWebSocket(request, listener(session.mode))
    }

    private fun listener(mode: TerminalMode) =
        object : WebSocketListener() {
            override fun onOpen(
                webSocket: WebSocket,
                response: okhttp3.Response,
            ) {
                reconnectDelaySeconds = INITIAL_RECONNECT_SECONDS
                socket = webSocket
            }

            override fun onMessage(
                webSocket: WebSocket,
                text: String,
            ) {
                try {
                    val event = Json.parseToJsonElement(text).jsonObject
                    val frame =
                        NotificationStreamFrame(
                            id = requireNotNull(event["id"]?.jsonPrimitive?.content) { "通知消息缺少编号" },
                            type = requireNotNull(event["type"]?.jsonPrimitive?.content) { "通知消息缺少类型" },
                            at = requireNotNull(event["at"]?.jsonPrimitive?.content) { "通知消息缺少时间" },
                            payload = requireNotNull(event["payload"]?.jsonObject).toString(),
                            rawJson = text,
                        )
                    app.acceptNotificationFrame(frame)
                    if (frame.type.startsWith("notify.")) postMessageNotification(mode)
                } catch (_: Exception) {
                    webSocket.close(POLICY_VIOLATION, "invalid notification frame")
                    closeSocket()
                    scheduleReconnect()
                }
            }

            override fun onFailure(
                webSocket: WebSocket,
                t: Throwable,
                response: okhttp3.Response?,
            ) {
                socket = null
                if (response != null &&
                    response.code in
                    setOf(
                        MobileHttpResponseException.HTTP_UNAUTHORIZED,
                        MobileHttpResponseException.HTTP_FORBIDDEN,
                        MobileHttpResponseException.HTTP_UPGRADE_REQUIRED,
                    )
                ) {
                    val outcome = app.handleMobileHttpResponse(response.code, "通知连接", response.body)
                    if (outcome != MobileSyncOutcome.RETRY) {
                        stopSelf()
                        return
                    }
                }
                scheduleReconnect()
            }

            override fun onClosing(
                webSocket: WebSocket,
                code: Int,
                reason: String,
            ) {
                webSocket.close(NORMAL_CLOSE, null)
            }

            override fun onClosed(
                webSocket: WebSocket,
                code: Int,
                reason: String,
            ) {
                socket = null
                scheduleReconnect()
            }
        }

    private fun scheduleReconnect() {
        if (stopping || reconnectScheduled) return
        reconnectScheduled = true
        val delay = reconnectDelaySeconds
        reconnectDelaySeconds = (reconnectDelaySeconds * 2).coerceAtMost(MAX_RECONNECT_SECONDS)
        mainHandler.postDelayed({
            reconnectScheduled = false
            if (stopping || app.activeSession() == null) {
                stopSelf()
            } else {
                executor?.execute(::synchronizeThenConnect)
            }
        }, TimeUnit.SECONDS.toMillis(delay))
    }

    private fun closeSocket() {
        socket?.cancel()
        socket = null
    }

    private fun postMessageNotification(mode: TerminalMode) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val text = NotificationBodyPolicy.display("收到新通知", mode)
        val notification =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }.setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("EAM")
                .setContentText(text)
                .setAutoCancel(true)
                .build()
        manager.notify(MESSAGE_NOTIFICATION_ID, notification)
    }

    private fun foregroundNotification(): Notification =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }.setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("EAM")
            .setContentText("厂内消息连接已启用")
            .setOngoing(true)
            .build()

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "EAM 在线消息", NotificationManager.IMPORTANCE_LOW))
    }

    private companion object {
        const val CHANNEL_ID = "eam-messaging"
        const val NOTIFICATION_ID = 1701
        const val MESSAGE_NOTIFICATION_ID = 1702
        const val INITIAL_RECONNECT_SECONDS = 1L
        const val MAX_RECONNECT_SECONDS = 60L
        const val NORMAL_CLOSE = 1000
        const val POLICY_VIOLATION = 1008
    }
}

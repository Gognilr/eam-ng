package com.plant.eam.app.sync

import com.plant.eam.app.security.TerminalMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.time.OffsetDateTime
import java.util.UUID

data class NotificationStreamFrame(
    val id: String,
    val type: String,
    val at: String,
    val payload: String,
    val rawJson: String,
)

/** P4 has no client ACK endpoint; connect invokes server replay for pending App deliveries. */
interface NotificationReconnectPort {
    fun synchronize()

    fun connect(onMessage: (NotificationStreamFrame) -> Unit)

    fun close()

    fun persist(
        messageId: UUID,
        recipientUserId: UUID,
        content: String,
    )

    fun triggerImmediateSync()
}

/** Reconnect order follows P4: synchronize first, then let the authenticated server open and replay its WebSocket session. */
class NotificationReconnectCoordinator(
    private val port: NotificationReconnectPort,
    private val currentUserId: UUID,
    private val terminalMode: TerminalMode,
) {
    fun onReconnected() {
        port.synchronize()
        port.connect { frame ->
            try {
                val messageId = validate(frame)
                if (frame.type == SYNC_HINT) {
                    port.triggerImmediateSync()
                } else {
                    val content = if (terminalMode == TerminalMode.SHARED) SHARED_NOTIFICATION else frame.rawJson
                    port.persist(messageId, currentUserId, content)
                }
            } catch (exception: Exception) {
                port.close()
                throw IllegalStateException("通知事件无效或无法本地持久化，已关闭 WebSocket", exception)
            }
        }
    }

    private fun validate(frame: NotificationStreamFrame): UUID {
        val id = UUID.fromString(frame.id)
        require(id.toString() == frame.id.lowercase()) { "通知消息编号格式无效" }
        require(frame.type in MESSAGE_TYPES || frame.type == SYNC_HINT) { "通知事件类型不受支持" }
        OffsetDateTime.parse(frame.at)
        require(Json.parseToJsonElement(frame.payload) is JsonObject) { "通知事件载荷必须是 JSON 对象" }
        require(Json.parseToJsonElement(frame.rawJson) is JsonObject) { "通知原始事件必须是 JSON 对象" }
        return id
    }

    private companion object {
        const val SYNC_HINT = "sync.hint"
        const val SHARED_NOTIFICATION = "有新任务"
        val MESSAGE_TYPES = setOf("notify.app", "notify.message", "notify.digest")
    }
}

object NotificationBodyPolicy {
    fun display(
        content: String,
        mode: TerminalMode,
    ): String = if (mode == TerminalMode.SHARED) "有新任务" else content
}

@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.sync.NotificationReconnectCoordinator
import com.plant.eam.app.sync.NotificationReconnectPort
import com.plant.eam.app.sync.NotificationStreamFrame
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.UUID

@DisplayName("AC-NTF-006 重连先同步再连接并按消息 UUID 本地持久化")
class AC_NTF_006_ReconnectTest {
    private val userId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
    private val messageId = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")
    private val frame =
        NotificationStreamFrame(
            messageId.toString(),
            "notify.app",
            "2026-10-01T08:00:00Z",
            """{"category":"URGENT","body":"具体消息正文"}""",
            """{"type":"notify.app","id":"$messageId","at":"2026-10-01T08:00:00Z","payload":{"category":"URGENT","body":"具体消息正文"}}""",
        )

    @Test
    fun `重连先同步再建立 WebSocket 收到服务端补发后才持久化`() {
        val events = mutableListOf<String>()
        val port = FakeReconnectPort(events, frame)

        NotificationReconnectCoordinator(port, userId, TerminalMode.PERSONAL).onReconnected()

        assertEquals(listOf("sync", "connect", "receive:$messageId", "persist:$messageId:$userId"), events)
        assertEquals(frame.rawJson, port.persistedContent)
        assertEquals(emptyList<String>(), port.acknowledgements)
    }

    @Test
    fun `共用终端落库只保留通用提示不持久化个人通知正文`() {
        val events = mutableListOf<String>()
        val port = FakeReconnectPort(events, frame)

        NotificationReconnectCoordinator(port, userId, TerminalMode.SHARED).onReconnected()

        assertEquals("有新任务", port.persistedContent)
    }

    @Test
    fun `校验或本地写入失败时关闭连接且不发送服务端 ACK`() {
        val events = mutableListOf<String>()
        val port = FakeReconnectPort(events, frame, failPersist = true)

        assertThrows(IllegalStateException::class.java) {
            NotificationReconnectCoordinator(port, userId, TerminalMode.PERSONAL).onReconnected()
        }

        assertEquals(listOf("sync", "connect", "receive:$messageId", "persist:$messageId:$userId", "close"), events)
        assertEquals(emptyList<String>(), port.acknowledgements)
    }

    @Test
    fun `消息编号类型时间或载荷无效时拒绝并关闭连接`() {
        for (invalid in listOf(
            frame.copy(id = "not-a-uuid"),
            frame.copy(type = "notify.unknown"),
            frame.copy(at = "not-a-date"),
            frame.copy(payload = "[]"),
        )) {
            val events = mutableListOf<String>()
            val port = FakeReconnectPort(events, invalid)

            assertThrows(IllegalStateException::class.java) {
                NotificationReconnectCoordinator(port, userId, TerminalMode.PERSONAL).onReconnected()
            }

            assertEquals("close", events.last())
            assertEquals(emptyList<String>(), port.acknowledgements)
        }
    }

    private class FakeReconnectPort(
        private val events: MutableList<String>,
        private val frame: NotificationStreamFrame,
        private val failPersist: Boolean = false,
    ) : NotificationReconnectPort {
        var persistedContent: String? = null
        val acknowledgements = mutableListOf<String>()

        override fun synchronize() {
            events += "sync"
        }

        override fun connect(onMessage: (NotificationStreamFrame) -> Unit) {
            events += "connect"
            events += "receive:${frame.id}"
            onMessage(frame)
        }

        override fun close() {
            events += "close"
        }

        override fun triggerImmediateSync() {
            events += "sync-hint"
        }

        override fun persist(
            messageId: UUID,
            recipientUserId: UUID,
            content: String,
        ) {
            events += "persist:$messageId:$recipientUserId"
            if (failPersist) error("本地数据库写入失败")
            persistedContent = content
        }
    }
}

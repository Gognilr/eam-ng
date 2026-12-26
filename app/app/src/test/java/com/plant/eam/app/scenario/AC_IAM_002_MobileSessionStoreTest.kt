@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.MutableClock
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.InMemoryMobileSessionStore
import com.plant.eam.app.security.MonotonicClock
import com.plant.eam.app.security.TerminalMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

@DisplayName("AC-IAM-002 在线会话按服务端空闲时长退出且令牌仅驻留内存")
class AC_IAM_002_MobileSessionStoreTest {
    @Test
    fun `共用终端使用服务端响应的七分钟而不复制五分钟默认值`() {
        val clock = MutableClock(Instant.parse("2026-10-01T00:00:00Z"))
        val monotonic = MutableMonotonicClock()
        val sessions = InMemoryMobileSessionStore(clock, monotonic)
        sessions.install(sharedSession(clock.instant(), 420))

        clock.advance(java.time.Duration.ofHours(-1))
        monotonic.advance(java.time.Duration.ofSeconds(419))
        assertEquals("access", sessions.active()?.accessToken)
        monotonic.advance(java.time.Duration.ofSeconds(1))
        assertNull(sessions.active())
    }

    @Test
    fun `共用终端缺少服务端空闲时长或个人终端收到该字段时拒绝`() {
        val now = Instant.parse("2026-10-01T00:00:00Z")
        val sessions = InMemoryMobileSessionStore(MutableClock(now))

        assertThrows(IllegalArgumentException::class.java) { sessions.install(sharedSession(now, null)) }
        assertThrows(IllegalArgumentException::class.java) {
            sessions.install(
                ActiveMobileSession(
                    UUID.fromString("0199a7a0-0000-7000-8000-000000000010"),
                    TerminalMode.PERSONAL,
                    "access",
                    now.plusSeconds(3600),
                    420,
                ),
            )
        }
    }

    private fun sharedSession(
        now: Instant,
        idleSeconds: Long?,
    ) = ActiveMobileSession(
        UUID.fromString("0199a7a0-0000-7000-8000-000000000011"),
        TerminalMode.SHARED,
        "access",
        now.plusSeconds(7200),
        idleSeconds,
    )

    private class MutableMonotonicClock : MonotonicClock {
        private var currentMillis = 0L

        override fun elapsedRealtimeMillis(): Long = currentMillis

        fun advance(duration: java.time.Duration) {
            currentMillis += duration.toMillis()
        }
    }
}

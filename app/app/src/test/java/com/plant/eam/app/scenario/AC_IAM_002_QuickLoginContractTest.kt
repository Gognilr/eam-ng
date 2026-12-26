@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.MutableClock
import com.plant.eam.app.security.MonotonicClock
import com.plant.eam.app.security.QrPayloadParser
import com.plant.eam.app.security.SharedSessionIdleTimer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

@DisplayName("AC-IAM-002 共用终端使用完整二维码载荷并按空闲时长退出")
class AC_IAM_002_QuickLoginContractTest {
    @Test
    fun `接受完整规范个人二维码但拒绝大小写空白与网址`() {
        val payload = "EAM1:USR:0123456789abcdef0123456789abcdef"

        assertEquals(payload, QrPayloadParser.parseUser(payload).value)
        assertThrows(IllegalArgumentException::class.java) { QrPayloadParser.parseUser(" $payload") }
        assertThrows(IllegalArgumentException::class.java) { QrPayloadParser.parseUser(payload.uppercase()) }
        assertThrows(IllegalArgumentException::class.java) { QrPayloadParser.parseUser("https://eam.invalid") }
    }

    @Test
    fun `共用登录五分钟空闲后结束且之前仍有效`() {
        val wallClock = MutableClock(Instant.parse("2026-10-01T00:00:00Z"))
        val monotonic = MutableMonotonicClock()
        val timer = SharedSessionIdleTimer(Duration.ofMinutes(5), monotonic)
        timer.authenticated()

        wallClock.advance(Duration.ofDays(-1))
        monotonic.advance(Duration.ofMinutes(4).plusSeconds(59))
        assertFalse(timer.isExpired())
        monotonic.advance(Duration.ofSeconds(1))
        assertTrue(timer.isExpired())
    }

    private class MutableMonotonicClock : MonotonicClock {
        private var currentMillis = 0L

        override fun elapsedRealtimeMillis(): Long = currentMillis

        fun advance(duration: Duration) {
            currentMillis += duration.toMillis()
        }
    }
}

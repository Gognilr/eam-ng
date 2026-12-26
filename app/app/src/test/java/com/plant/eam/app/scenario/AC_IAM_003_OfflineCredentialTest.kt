@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.MutableClock
import com.plant.eam.app.security.Argon2idPhcVerifier
import com.plant.eam.app.security.DeviceMode
import com.plant.eam.app.security.OfflineCredential
import com.plant.eam.app.security.OfflineCredentialSnapshot
import com.plant.eam.app.security.OfflineLoginAttemptStore
import com.plant.eam.app.security.OfflineLoginService
import com.plant.eam.app.security.OfflineLoginSubject
import com.plant.eam.app.security.OfflineMedium
import com.plant.eam.app.security.QrPayloadParser
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

@DisplayName("AC-IAM-003 离线登录只验证服务端下发凭据且锁定与有效期生效")
class AC_IAM_003_OfflineCredentialTest {
    @Test
    fun `仅从已下发成员集合解析用户且五次错误锁定十五分钟`() {
        val now = Instant.parse("2026-10-01T00:00:00Z")
        val clock = MutableClock(now)
        val attempts = OfflineLoginAttemptStore.InMemory(clock)
        val service = OfflineLoginService(Argon2idPhcVerifier(), attempts, clock, 5, Duration.ofMinutes(15))
        val payload = "EAM1:USR:0123456789abcdef0123456789abcdef"
        val hash = springSecurityCompatibleHash("123456")
        val expectedUser = UUID.fromString("0199a7a0-0000-7000-8000-000000000001")
        val snapshot =
            OfflineCredentialSnapshot(
                synchronizedAt = now,
                validUntil = now.plus(Duration.ofHours(12)),
                credentials =
                    listOf(
                        OfflineCredential(expectedUser, QrPayloadParser.sha256(payload), null, null, hash, now.plus(Duration.ofHours(12))),
                    ),
                sharedSessionIdleSeconds = 300,
            )

        repeat(5) {
            assertThrows(IllegalArgumentException::class.java) {
                service.authenticate(snapshot, OfflineMedium.Qr(payload), "999999", DeviceMode.SHARED)
            }
        }
        assertThrows(IllegalStateException::class.java) {
            service.authenticate(snapshot, OfflineMedium.Qr(payload), "123456", DeviceMode.SHARED)
        }
        clock.advance(Duration.ofMinutes(15))
        assertEquals(
            OfflineLoginSubject(expectedUser),
            service.authenticate(snapshot, OfflineMedium.Qr(payload), "123456", DeviceMode.SHARED),
        )
    }

    @Test
    fun `拒绝个人终端过期凭据越组标识和非固定 Argon 参数`() {
        val now = Instant.parse("2026-10-01T00:00:00Z")
        val clock = MutableClock(now)
        val service =
            OfflineLoginService(
                Argon2idPhcVerifier(),
                OfflineLoginAttemptStore.InMemory(clock),
                clock,
                5,
                Duration.ofMinutes(15),
            )
        val user = UUID.fromString("0199a7a0-0000-7000-8000-000000000002")
        val payload = "EAM1:USR:0123456789abcdef0123456789abcdef"
        val credential = OfflineCredential(user, QrPayloadParser.sha256(payload), null, null, springSecurityCompatibleHash("123456"), now)
        val snapshot = OfflineCredentialSnapshot(now.minusSeconds(1), now, listOf(credential))

        assertThrows(IllegalStateException::class.java) {
            service.authenticate(snapshot, OfflineMedium.Qr(payload), "123456", DeviceMode.PERSONAL)
        }
        assertThrows(IllegalStateException::class.java) {
            service.authenticate(snapshot, OfflineMedium.Qr(payload), "123456", DeviceMode.SHARED)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Argon2idPhcVerifier().verify("123456", springSecurityCompatibleHash("123456").replace("m=16384", "m=1048576"))
        }
        assertTrue(Argon2idPhcVerifier().verify("123456", springSecurityCompatibleHash("123456")))
    }

    @Test
    fun `离线凭据不得使用客户端推算的有效截止时间`() {
        val now = Instant.parse("2026-10-01T00:00:00Z")
        val clock = MutableClock(now)
        val service = OfflineLoginService(Argon2idPhcVerifier(), OfflineLoginAttemptStore.InMemory(clock), clock, 5, Duration.ofMinutes(15))
        val user = UUID.fromString("0199a7a0-0000-7000-8000-000000000003")
        val payload = "EAM1:USR:0123456789abcdef0123456789abcdef"
        val credential =
            OfflineCredential(
                user,
                QrPayloadParser.sha256(payload),
                null,
                null,
                springSecurityCompatibleHash("123456"),
                now.plus(Duration.ofHours(13)),
            )
        val mismatched = OfflineCredentialSnapshot(now, now.plus(Duration.ofHours(12)), listOf(credential))

        assertThrows(IllegalStateException::class.java) {
            service.authenticate(mismatched, OfflineMedium.Qr(payload), "123456", DeviceMode.SHARED)
        }
    }

    @Test
    fun `离线共用登录缺少服务端空闲时长时拒绝`() {
        val now = Instant.parse("2026-10-01T00:00:00Z")
        val clock = MutableClock(now)
        val service = OfflineLoginService(Argon2idPhcVerifier(), OfflineLoginAttemptStore.InMemory(clock), clock, 5, Duration.ofMinutes(15))
        val user = UUID.fromString("0199a7a0-0000-7000-8000-000000000004")
        val payload = "EAM1:USR:0123456789abcdef0123456789abcdef"
        val hash = springSecurityCompatibleHash("123456")
        val snapshot =
            OfflineCredentialSnapshot(
                now,
                now.plus(Duration.ofHours(12)),
                listOf(OfflineCredential(user, QrPayloadParser.sha256(payload), null, null, hash, now.plus(Duration.ofHours(12)))),
                sharedSessionIdleSeconds = null,
            )

        assertThrows(IllegalStateException::class.java) {
            service.authenticate(snapshot, OfflineMedium.Qr(payload), "123456", DeviceMode.SHARED)
        }
    }

    private fun springSecurityCompatibleHash(pin: String): String {
        val salt = ByteArray(16) { it.toByte() }
        val output = ByteArray(32)
        val parameters =
            Argon2Parameters
                .Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(16384)
                .withIterations(2)
                .withParallelism(1)
                .withSalt(salt)
                .build()
        Argon2BytesGenerator().apply { init(parameters) }.generateBytes(pin.toCharArray(), output)
        val encoder = Base64.getEncoder().withoutPadding()
        return "\$argon2id\$v=19\$m=16384,t=2,p=1\$${encoder.encodeToString(salt)}\$${encoder.encodeToString(output)}"
    }
}

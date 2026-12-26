package com.plant.eam.app.security

import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID

data class OfflineCredential(
    val userId: UUID,
    val qrHash: String?,
    val cardHash: String?,
    val cardSalt: String?,
    val pinHash: String,
    val expiresAt: Instant,
    val name: String? = null,
    val empNo: String? = null,
)

data class OfflineCredentialSnapshot(
    val synchronizedAt: Instant,
    val validUntil: Instant,
    val credentials: List<OfflineCredential>,
    val sharedSessionIdleSeconds: Long? = null,
)

sealed interface OfflineMedium {
    data class Qr(
        val payload: String,
    ) : OfflineMedium

    data class Card(
        val uid: String,
    ) : OfflineMedium
}

data class OfflineLoginSubject(
    val userId: UUID,
)

interface OfflineLoginAttemptStore {
    fun lockedUntil(userId: UUID): Instant?

    fun recordFailure(
        userId: UUID,
        maximumFailures: Int,
        lockDuration: Duration,
    )

    fun recordSuccess(userId: UUID)

    class InMemory(
        private val clock: Clock,
    ) : OfflineLoginAttemptStore {
        private data class Attempt(
            var failures: Int = 0,
            var lockedUntil: Instant? = null,
        )

        private val attempts = mutableMapOf<UUID, Attempt>()

        @Synchronized
        override fun lockedUntil(userId: UUID): Instant? {
            val lockedUntil = attempts[userId]?.lockedUntil ?: return null
            if (!clock.instant().isBefore(lockedUntil)) {
                attempts[userId]?.lockedUntil = null
                attempts[userId]?.failures = 0
                return null
            }
            return lockedUntil
        }

        @Synchronized
        override fun recordFailure(
            userId: UUID,
            maximumFailures: Int,
            lockDuration: Duration,
        ) {
            val attempt = attempts.getOrPut(userId) { Attempt() }
            attempt.failures += 1
            if (attempt.failures >= maximumFailures) attempt.lockedUntil = clock.instant().plus(lockDuration)
        }

        @Synchronized
        override fun recordSuccess(userId: UUID) {
            attempts.remove(userId)
        }
    }
}

class OfflineLoginService(
    private val verifier: Argon2idPhcVerifier,
    private val attempts: OfflineLoginAttemptStore,
    private val clock: Clock,
    private val maximumFailures: Int,
    private val lockDuration: Duration,
) {
    init {
        require(maximumFailures > 0)
        require(!lockDuration.isNegative && !lockDuration.isZero)
    }

    @Synchronized
    fun authenticate(
        snapshot: OfflineCredentialSnapshot,
        medium: OfflineMedium,
        pin: String,
        deviceMode: DeviceMode,
    ): OfflineLoginSubject {
        check(deviceMode == DeviceMode.SHARED) { "离线快速登录仅允许共用终端" }
        check(snapshot.sharedSessionIdleSeconds != null && snapshot.sharedSessionIdleSeconds > 0) {
            "离线凭据快照缺少有效空闲退出时长"
        }
        val now = clock.instant()
        check(!snapshot.synchronizedAt.isAfter(now) && now.isBefore(snapshot.validUntil)) { "离线凭据快照已过期或时间无效" }
        val credential = findCredential(snapshot, medium) ?: throw IllegalArgumentException("离线身份凭据无效")
        check(credential.expiresAt == snapshot.validUntil && now.isBefore(credential.expiresAt)) { "离线凭据已过期或与服务端时点不一致" }
        check(attempts.lockedUntil(credential.userId) == null) { "离线身份已锁定" }
        require(pin.matches(Regex("[0-9]{6}"))) { "PIN 格式无效" }

        val matches = verifier.verify(pin, credential.pinHash)
        if (!matches) {
            attempts.recordFailure(credential.userId, maximumFailures, lockDuration)
            throw IllegalArgumentException("离线身份凭据无效")
        }
        attempts.recordSuccess(credential.userId)
        return OfflineLoginSubject(credential.userId)
    }

    private fun findCredential(
        snapshot: OfflineCredentialSnapshot,
        medium: OfflineMedium,
    ): OfflineCredential? =
        when (medium) {
            is OfflineMedium.Qr -> {
                val canonical = QrPayloadParser.parseUser(medium.payload)
                val hash = QrPayloadParser.sha256(canonical.value)
                snapshot.credentials.singleOrNull { it.qrHash == hash }
            }

            is OfflineMedium.Card -> {
                val uid = medium.uid.uppercase(Locale.ROOT)
                require(uid.matches(Regex("[0-9A-F]+"))) { "IC 卡 UID 格式无效" }
                snapshot.credentials.singleOrNull { credential ->
                    val salt = credential.cardSalt ?: return@singleOrNull false
                    val cardHash = credential.cardHash ?: return@singleOrNull false
                    if (!salt.matches(Regex("[0-9a-f]{32}"))) return@singleOrNull false
                    MessageDigest.isEqual(cardHash.toByteArray(Charsets.US_ASCII), sha256("$uid$salt").toByteArray(Charsets.US_ASCII))
                }
            }
        }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") {
            "%02x".format(it)
        }
}

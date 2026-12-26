package com.plant.eam.app.database

import com.plant.eam.app.security.OfflineLoginAttemptStore
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

class RoomOfflineLoginAttemptStore(
    private val dao: CredentialDao,
    private val clock: Clock,
) : OfflineLoginAttemptStore {
    @Synchronized
    override fun lockedUntil(userId: UUID): Instant? {
        val attempt = dao.attempt(userId.toString()) ?: return null
        val lockedUntil = attempt.lockedUntil ?: return null
        if (!clock.instant().isBefore(lockedUntil)) {
            dao.clearAttempt(userId.toString())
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
        val previous = dao.attempt(userId.toString())
        val failures = (previous?.failures ?: 0) + 1
        val lockUntil = if (failures >= maximumFailures) clock.instant().plus(lockDuration) else null
        dao.upsertAttempt(LoginAttemptEntity(userId.toString(), failures, lockUntil))
    }

    @Synchronized
    override fun recordSuccess(userId: UUID) = dao.clearAttempt(userId.toString())
}

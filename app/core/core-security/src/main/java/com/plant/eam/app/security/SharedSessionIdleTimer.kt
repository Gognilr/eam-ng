package com.plant.eam.app.security

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

fun interface MonotonicClock {
    fun elapsedRealtimeMillis(): Long
}

class SharedSessionIdleTimer(
    private val idleTimeout: Duration,
    private val monotonicClock: MonotonicClock,
) {
    private val idleTimeoutMillis = idleTimeout.toMillis()
    private var lastActivityMillis: Long? = null

    init {
        require(!idleTimeout.isNegative && !idleTimeout.isZero && idleTimeoutMillis > 0) { "空闲超时必须为正数" }
    }

    @Synchronized
    fun authenticated() {
        lastActivityMillis = monotonicClock.elapsedRealtimeMillis()
    }

    @Synchronized
    fun recordActivity() {
        if (lastActivityMillis != null) lastActivityMillis = monotonicClock.elapsedRealtimeMillis()
    }

    @Synchronized
    fun isExpired(): Boolean = remainingMillis() == 0L

    @Synchronized
    fun remainingMillis(): Long {
        val last = lastActivityMillis ?: return 0
        val elapsed = monotonicClock.elapsedRealtimeMillis() - last
        if (elapsed < 0 || elapsed >= idleTimeoutMillis) return 0
        return idleTimeoutMillis - elapsed
    }

    @Synchronized
    fun clear() {
        lastActivityMillis = null
    }
}

enum class DeviceMode { SHARED, PERSONAL }

enum class TerminalMode { SHARED, PERSONAL }

data class ActiveMobileSession(
    val userId: UUID,
    val mode: TerminalMode,
    val accessToken: String,
    val accessExpiresAt: Instant,
    val sharedSessionIdleSeconds: Long?,
) {
    init {
        require(accessToken.isNotBlank()) { "移动访问令牌不能为空" }
        if (mode == TerminalMode.SHARED) {
            require(sharedSessionIdleSeconds != null && sharedSessionIdleSeconds > 0) { "共用会话缺少服务端空闲退出时长" }
        } else {
            require(sharedSessionIdleSeconds == null) { "个人会话不能携带共用终端空闲时长" }
        }
    }
}

/** 令牌只保存在进程内；进程重建后必须重新认证或解锁个人终端刷新令牌。 */
class InMemoryMobileSessionStore(
    private val clock: Clock,
    private val monotonicClock: MonotonicClock = MonotonicClock { System.nanoTime() / NANOS_PER_MILLISECOND },
) {
    private var session: ActiveMobileSession? = null
    private var idleTimer: SharedSessionIdleTimer? = null

    @Synchronized
    fun install(session: ActiveMobileSession) {
        this.session = session
        idleTimer =
            if (session.mode == TerminalMode.SHARED) {
                SharedSessionIdleTimer(Duration.ofSeconds(requireNotNull(session.sharedSessionIdleSeconds)), monotonicClock)
                    .also(SharedSessionIdleTimer::authenticated)
            } else {
                null
            }
    }

    @Synchronized
    fun active(): ActiveMobileSession? {
        val current = session ?: return null
        if (!clock.instant().isBefore(current.accessExpiresAt) || idleTimer?.isExpired() == true) {
            clear()
            return null
        }
        return current
    }

    @Synchronized
    fun recordActivity() {
        if (active() != null) idleTimer?.recordActivity()
    }

    @Synchronized
    fun idleRemainingMillis(): Long? = if (session?.mode == TerminalMode.SHARED) idleTimer?.remainingMillis() else null

    @Synchronized
    fun nextExpiryDelayMillis(): Long? {
        val current = session ?: return null
        val accessRemainingMillis = Duration.between(clock.instant(), current.accessExpiresAt).toMillis().coerceAtLeast(0)
        val idleRemainingMillis = idleTimer?.remainingMillis()
        return listOfNotNull(accessRemainingMillis, idleRemainingMillis).minOrNull()
    }

    @Synchronized
    fun clear() {
        session = null
        idleTimer?.clear()
        idleTimer = null
    }

    private companion object {
        const val NANOS_PER_MILLISECOND = 1_000_000L
    }
}

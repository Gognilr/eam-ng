package com.plant.eam.app

import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.feature.demo.data.DemoDrafts
import com.plant.eam.app.feature.demo.data.RoomDemoRows
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.app.sync.MobilePullRequest
import com.plant.eam.app.sync.MobilePullResponse
import com.plant.eam.app.sync.MobileSyncGateway
import java.time.Clock
import java.time.OffsetDateTime
import java.util.UUID

internal fun exampleAvailable(registration: TerminalRegistration?) =
    registration?.mode == TerminalMode.SHARED && registration.deviceKind in setOf("EX_PHONE", "EX_PAD")

internal fun exampleWindow(
    registration: TerminalRegistration,
    user: UUID,
    database: EamDatabase,
    clock: Clock,
    current: () -> Boolean,
): ScopedWindow? {
    if (!exampleAvailable(registration)) return null
    return DemoWindow(DemoDrafts(RoomDemoRows(database), "$user|${registration.deviceNo}", clock, current), user)
}

internal class DemoWindow(
    private val drafts: DemoDrafts,
    private val user: UUID,
) : ScopedWindow {
    override fun pull(
        gateway: MobileSyncGateway,
        request: MobilePullRequest,
    ): MobilePullResponse =
        synchronized(lock) {
            val input = request.copy(windowed = request.windowed + (APPROVERS to drafts.versions()))
            val initial =
                try {
                    gateway.pull(input)
                } catch (failure: Exception) {
                    // 首包在生成客户端解码或校验时已失败。断网保留有效窗口，拒绝或缺值不沿用旧人选。
                    if (failure is IllegalArgumentException ||
                        (failure is MobileHttpResponseException && (failure.requiresReauthentication || failure.requiresUpgrade))
                    ) {
                        runCatching { drafts.invalidateOptions() }.exceptionOrNull()?.let(failure::addSuppressed)
                    }
                    throw failure
                }
            val until = initial.credentialsValidUntil

            fun page(response: MobilePullResponse) =
                response.datasets.singleOrNull { it.code == APPROVERS }?.takeIf {
                    response.modules["demo"] == true &&
                        response.credentials?.singleOrNull { it.userId == user }?.expiresAt == response.credentialsValidUntil &&
                        until != null && response.credentialsValidUntil?.let { it >= until } == true &&
                        response.sharedSessionIdleSeconds == initial.sharedSessionIdleSeconds &&
                        (response.sharedSessionIdleSeconds ?: 0) > 0
                }
            drafts.refresh(page(initial), OffsetDateTime.parse(initial.serverTime).toInstant(), until) { versions ->
                val next = MobilePullRequest(request.appVersion, emptyMap(), mapOf(APPROVERS to versions), setOf(APPROVERS))
                page(gateway.pull(next))
            }
            initial
        }

    private companion object {
        val lock = Any()
    }
}

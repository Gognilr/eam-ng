@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.generated.api.MobileAuthControllerApi
import com.plant.eam.app.generated.model.CurrentUser
import com.plant.eam.app.generated.model.IamMobileChangePasswordRequest
import com.plant.eam.app.generated.model.IamMobilePasswordLoginRequest
import com.plant.eam.app.generated.model.IamMobileQuickLoginRequest
import com.plant.eam.app.generated.model.IamMobileRefreshRequest
import com.plant.eam.app.generated.model.IamMobileTokenResponse
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.InMemoryMobileSessionStore
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.app.security.TerminalRegistrationStore
import com.plant.eam.app.terminal.TerminalAuthenticationRepository
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import retrofit2.Response
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

@DisplayName("AC-IAM-002 移动认证只按已登记终端类型建立会话")
class AC_IAM_002_TerminalAuthenticationRepositoryTest {
    private val now = Instant.parse("2026-10-01T12:00:00Z")
    private val userId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
    private val accessExpiry = OffsetDateTime.ofInstant(now.plusSeconds(3600), ZoneOffset.UTC)
    private val refreshExpiry = OffsetDateTime.ofInstant(now.plusSeconds(86_400), ZoneOffset.UTC)

    @Test
    fun `共用终端提交完整二维码 PIN 并采用服务端空闲时长且不保存刷新令牌`() =
        runBlocking {
            val api = RecordingAuthApi(token(sharedIdleSeconds = 420))
            val sessions = InMemoryMobileSessionStore(Clock.fixed(now, ZoneOffset.UTC))
            val repository = repository(TerminalMode.SHARED, api, sessions)
            val payload = "EAM1:USR:0123456789abcdef0123456789abcdef"

            val result = repository.quickLogin("QR", payload, "123456")

            assertEquals(payload, api.quickRequest?.credential)
            assertEquals("123456", api.quickRequest?.pin)
            assertEquals("QR", api.quickRequest?.credentialType)
            assertEquals(420L, result.session.sharedSessionIdleSeconds)
            assertEquals(result.session, sessions.active())
            assertNull(result.refreshToken)
        }

    @Test
    fun `缺失登记或个人终端不能发起共用快速登录`() {
        val noRegistration =
            TerminalAuthenticationRepository(
                RecordingAuthApi(token(420)),
                FixedRegistrationStore(null),
                InMemoryMobileSessionStore(Clock.fixed(now, ZoneOffset.UTC)),
                Clock.fixed(now, ZoneOffset.UTC),
            )
        assertThrows(IllegalStateException::class.java) { runBlocking { noRegistration.quickLogin("QR", "x", "123456") } }

        val personal =
            repository(TerminalMode.PERSONAL, RecordingAuthApi(token(420)), InMemoryMobileSessionStore(Clock.fixed(now, ZoneOffset.UTC)))
        assertThrows(IllegalStateException::class.java) { runBlocking { personal.quickLogin("QR", "x", "123456") } }
    }

    @Test
    fun `共用快速登录不接受缺失或非正服务端空闲时长`() {
        for (seconds in listOf(null, 0L, -1L)) {
            val sessions = InMemoryMobileSessionStore(Clock.fixed(now, ZoneOffset.UTC))
            val repository = repository(TerminalMode.SHARED, RecordingAuthApi(token(seconds)), sessions)
            assertThrows(IllegalStateException::class.java) { runBlocking { repository.quickLogin("CARD", "04AABB", "123456") } }
            assertNull(sessions.active())
        }
    }

    @Test
    fun `个人终端账号口令登录保留刷新令牌交由生物识别保险库处理`() =
        runBlocking {
            val api = RecordingAuthApi(token(sharedIdleSeconds = null))
            val sessions = InMemoryMobileSessionStore(Clock.fixed(now, ZoneOffset.UTC))
            val repository = repository(TerminalMode.PERSONAL, api, sessions)

            val result = repository.personalLogin("operator", "secret")

            assertEquals("operator", api.passwordRequest?.username)
            assertEquals("secret", api.passwordRequest?.password)
            assertEquals("refresh-token", result.refreshToken)
            assertEquals(sessions.active(), result.session)
            assertEquals(TerminalMode.PERSONAL, result.session.mode)
            assertNull(result.session.sharedSessionIdleSeconds)
        }

    @Test
    fun `个人登录响应带共用时长时不建立会话`() =
        runBlocking {
            val sessions = InMemoryMobileSessionStore(Clock.fixed(now, ZoneOffset.UTC))
            val repository = repository(TerminalMode.PERSONAL, RecordingAuthApi(token(300)), sessions)

            assertThrows(IllegalStateException::class.java) { runBlocking { repository.personalLogin("operator", "secret") } }
            assertNull(sessions.active())
        }

    private fun repository(
        mode: TerminalMode,
        api: RecordingAuthApi,
        sessions: InMemoryMobileSessionStore,
    ) = TerminalAuthenticationRepository(
        api,
        FixedRegistrationStore(registration(mode)),
        sessions,
        Clock.fixed(now, ZoneOffset.UTC),
    )

    private fun registration(mode: TerminalMode) =
        TerminalRegistration(
            "TERM-1",
            if (mode == TerminalMode.SHARED) "EX_PAD" else "PHONE",
            mode,
            "key",
            now.plusSeconds(86_400),
            now,
        )

    private fun token(sharedIdleSeconds: Long?) =
        IamMobileTokenResponse(
            accessToken = "access-token",
            refreshToken = "refresh-token",
            userId = userId,
            loginType = if (sharedIdleSeconds == null) "PASSWORD" else "QR_PIN",
            accessExpiresAt = accessExpiry,
            refreshExpiresAt = refreshExpiry,
            sharedSessionIdleSeconds = sharedIdleSeconds,
        )

    private class FixedRegistrationStore(
        private val registration: TerminalRegistration?,
    ) : TerminalRegistrationStore {
        override fun save(registration: TerminalRegistration) = error("test registration is fixed")

        override fun load(): TerminalRegistration? = registration

        override fun clear() = error("test registration is fixed")
    }

    private class RecordingAuthApi(
        private val loginResponse: IamMobileTokenResponse,
    ) : MobileAuthControllerApi {
        var quickRequest: IamMobileQuickLoginRequest? = null
        var passwordRequest: IamMobilePasswordLoginRequest? = null

        override suspend fun quickLogin(iamMobileQuickLoginRequest: IamMobileQuickLoginRequest): Response<IamMobileTokenResponse> {
            quickRequest = iamMobileQuickLoginRequest
            return Response.success(loginResponse)
        }

        override suspend fun login(iamMobilePasswordLoginRequest: IamMobilePasswordLoginRequest): Response<IamMobileTokenResponse> {
            passwordRequest = iamMobilePasswordLoginRequest
            return Response.success(loginResponse)
        }

        override suspend fun refresh(iamMobileRefreshRequest: IamMobileRefreshRequest): Response<IamMobileTokenResponse> =
            Response.success(loginResponse)

        override suspend fun logout(): Response<Unit> = Response.success(Unit)

        override suspend fun me(): Response<CurrentUser> = Response.success(CurrentUser())

        override suspend fun changePassword(iamMobileChangePasswordRequest: IamMobileChangePasswordRequest): Response<Unit> =
            Response.success(Unit)
    }
}

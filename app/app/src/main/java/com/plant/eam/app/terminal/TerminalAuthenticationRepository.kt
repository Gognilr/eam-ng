package com.plant.eam.app.terminal

import com.plant.eam.app.generated.api.MobileAuthControllerApi
import com.plant.eam.app.generated.model.IamMobilePasswordLoginRequest
import com.plant.eam.app.generated.model.IamMobileQuickLoginRequest
import com.plant.eam.app.generated.model.IamMobileTokenResponse
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.InMemoryMobileSessionStore
import com.plant.eam.app.security.QrPayloadParser
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.app.security.TerminalRegistrationStore
import retrofit2.Response
import java.io.IOException
import java.time.Clock
import java.time.Instant

data class MobileAuthenticationResult(
    val session: ActiveMobileSession,
    val refreshToken: String?,
    val refreshExpiresAt: Instant?,
)

/** 移动登录只使用终端登记和服务端响应建立会话；访问令牌只放进程内会话存储。 */
class TerminalAuthenticationRepository(
    private val api: MobileAuthControllerApi,
    private val registrations: TerminalRegistrationStore,
    private val sessions: InMemoryMobileSessionStore,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun quickLogin(
        credentialType: String,
        credential: String,
        pin: String,
    ): MobileAuthenticationResult {
        val registration = requireRegistration(TerminalMode.SHARED)
        require(credentialType == QR_CREDENTIAL || credentialType == CARD_CREDENTIAL) { "快速登录凭据类型无效" }
        require(pin.matches(PIN_PATTERN)) { "PIN 格式无效" }
        val canonicalCredential =
            when (credentialType) {
                QR_CREDENTIAL -> {
                    QrPayloadParser.parseUser(credential).value
                }

                CARD_CREDENTIAL -> {
                    require(credential.matches(CARD_UID_PATTERN)) { "IC 卡 UID 格式无效" }
                    credential
                }

                else -> {
                    error("已校验的凭据类型无效")
                }
            }
        val response =
            api
                .quickLogin(IamMobileQuickLoginRequest(credentialType, canonicalCredential, pin))
                .requireBody("快速登录")
        val result = buildResult(response, registration, expectedLoginType = if (credentialType == QR_CREDENTIAL) "QR_PIN" else "CARD_PIN")
        check(result.session.sharedSessionIdleSeconds != null) { "共用终端登录响应缺少服务端空闲时长" }
        sessions.install(result.session)
        return result.copy(refreshToken = null, refreshExpiresAt = null)
    }

    suspend fun personalLogin(
        username: String,
        password: String,
    ): MobileAuthenticationResult {
        val registration = requireRegistration(TerminalMode.PERSONAL)
        require(username.isNotBlank() && password.isNotEmpty()) { "账号口令不能为空" }
        val response = api.login(IamMobilePasswordLoginRequest(username, password)).requireBody("账号登录")
        val result = buildResult(response, registration, expectedLoginType = "PASSWORD")
        check(result.session.sharedSessionIdleSeconds == null) { "个人终端登录响应不得包含共用终端空闲时长" }
        val refreshToken = requireNotNull(response.refreshToken?.takeIf(String::isNotBlank)) { "个人终端登录响应缺少刷新令牌" }
        val refreshExpiresAt = requireNotNull(response.refreshExpiresAt) { "个人终端登录响应缺少刷新令牌到期时点" }.toInstant()
        check(refreshExpiresAt.isAfter(clock.instant())) { "个人终端刷新令牌已过期" }
        sessions.install(result.session)
        return result.copy(refreshToken = refreshToken, refreshExpiresAt = refreshExpiresAt)
    }

    suspend fun refreshPersonal(refreshToken: String): MobileAuthenticationResult {
        val registration = requireRegistration(TerminalMode.PERSONAL)
        require(refreshToken.isNotBlank()) { "刷新令牌不能为空" }
        val response =
            api
                .refresh(
                    com.plant.eam.app.generated.model
                        .IamMobileRefreshRequest(refreshToken),
                ).requireBody("刷新会话")
        val result = buildResult(response, registration, expectedLoginType = "PASSWORD")
        check(result.session.sharedSessionIdleSeconds == null) { "个人终端刷新响应不得包含共用终端空闲时长" }
        val rotatedToken = requireNotNull(response.refreshToken?.takeIf(String::isNotBlank)) { "刷新响应缺少刷新令牌" }
        val rotatedExpiry = requireNotNull(response.refreshExpiresAt) { "刷新响应缺少刷新令牌到期时点" }.toInstant()
        check(rotatedExpiry.isAfter(clock.instant())) { "刷新响应令牌已过期" }
        sessions.install(result.session)
        return result.copy(refreshToken = rotatedToken, refreshExpiresAt = rotatedExpiry)
    }

    private fun requireRegistration(mode: TerminalMode): TerminalRegistration {
        val registration = registrations.load() ?: throw IllegalStateException("终端尚未注册")
        check(registration.mode == mode) { "当前终端模式不允许此登录方式" }
        return registration
    }

    private fun buildResult(
        response: IamMobileTokenResponse,
        registration: TerminalRegistration,
        expectedLoginType: String,
    ): MobileAuthenticationResult {
        val accessToken = requireNotNull(response.accessToken?.takeIf(String::isNotBlank)) { "移动登录响应缺少访问令牌" }
        val userId = requireNotNull(response.userId) { "移动登录响应缺少用户编号" }
        val loginType = requireNotNull(response.loginType) { "移动登录响应缺少登录方式" }
        check(loginType == expectedLoginType) { "移动登录响应方式与请求不一致" }
        val accessExpiresAt = requireNotNull(response.accessExpiresAt) { "移动登录响应缺少访问令牌到期时点" }.toInstant()
        check(accessExpiresAt.isAfter(clock.instant())) { "移动访问令牌已过期" }
        if (registration.mode == TerminalMode.SHARED) {
            requireNotNull(response.sharedSessionIdleSeconds?.takeIf { it > 0 }) { "共用终端登录响应缺少有效空闲时长" }
        } else {
            check(response.sharedSessionIdleSeconds == null) { "个人终端登录响应包含共用终端空闲时长" }
        }
        return MobileAuthenticationResult(
            ActiveMobileSession(userId, registration.mode, accessToken, accessExpiresAt, response.sharedSessionIdleSeconds),
            response.refreshToken,
            response.refreshExpiresAt?.toInstant(),
        )
    }

    private fun <T> Response<T>.requireBody(action: String): T {
        if (!isSuccessful) {
            throw MobileHttpResponseException.fromResponse(code(), action, errorBody())
        }
        return body() ?: throw IOException("移动${action}响应为空")
    }

    private companion object {
        const val QR_CREDENTIAL = "QR"
        const val CARD_CREDENTIAL = "CARD"
        val PIN_PATTERN = Regex("[0-9]{6}")
        val CARD_UID_PATTERN = Regex("[0-9A-F]+")
    }
}

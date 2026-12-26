@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.TestCertificates
import com.plant.eam.app.network.OriginBoundAuthInterceptor
import com.plant.eam.app.network.TrustedHttpClientFactory
import com.plant.eam.app.security.EnrollmentTrustConfig
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicReference

@DisplayName("AC-IAM-004 移动 HTTP 客户端限定部署 origin、私有根和请求头令牌")
class AC_IAM_004_TrustedHttpClientTest {
    @Test
    @DisplayName("访问令牌仅写入部署 origin 请求的 Authorization 头")
    fun accessTokenIsBoundToConfiguredOrigin() {
        val token = AtomicReference<String?>("session-secret")
        val interceptor = OriginBoundAuthInterceptor("https://eam.plant.invalid:8443") { token.get() }
        val request =
            Request
                .Builder()
                .url("https://eam.plant.invalid:8443/mapi/v1/sync/pull")
                .header("Authorization", "Bearer caller-value")
                .build()

        val authorized = interceptor.prepare(request)

        assertEquals("Bearer session-secret", authorized.header("Authorization"))
        assertFalse(authorized.url.toString().contains("session-secret"))
        token.set(null)
        assertEquals(null, interceptor.prepare(request).header("Authorization"))
    }

    @Test
    @DisplayName("拒绝跨 origin、非 HTTPS 和 URL 查询中的认证凭据")
    fun rejectsUntrustedDestinationAndUrlCredentials() {
        val interceptor = OriginBoundAuthInterceptor("https://eam.plant.invalid") { null }

        assertThrows(IllegalArgumentException::class.java) {
            interceptor.prepare(Request.Builder().url("https://outside.invalid/mapi/v1/sync/pull").build())
        }
        assertThrows(IllegalArgumentException::class.java) {
            interceptor.prepare(Request.Builder().url("http://eam.plant.invalid/mapi/v1/sync/pull").build())
        }
        assertThrows(IllegalArgumentException::class.java) {
            interceptor.prepare(Request.Builder().url("https://eam.plant.invalid/mapi/v1/sync/pull?access_token=secret").build())
        }
    }

    @Test
    @DisplayName("配置企业私有根并且关闭跳转，防止请求转发到其他主机")
    fun requiresPrivateRootAndDisablesRedirects() {
        val client =
            TrustedHttpClientFactory().create(
                EnrollmentTrustConfig("https://eam.plant.invalid", TestCertificates.privateRootPem()),
            )

        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
    }
}

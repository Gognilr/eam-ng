package com.plant.eam.app.network

import android.content.Context
import com.plant.eam.app.security.EnrollmentTrustConfig
import com.plant.eam.app.security.EnrollmentTrustPolicy
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.net.URI
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.Clock
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class TrustedHttpClientFactory(
    private val clock: Clock = Clock.systemUTC(),
) {
    fun create(
        config: EnrollmentTrustConfig,
        clientKeyAlias: String? = null,
        requireClientCertificate: Boolean = false,
    ): OkHttpClient {
        val trust = EnrollmentTrustPolicy(config)
        val trustStore =
            KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setCertificateEntry("eam-private-root", trust.privateRoot)
            }
        val trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trustStore) }
        val trustManager =
            trustManagers.trustManagers.filterIsInstance<X509TrustManager>().singleOrNull()
                ?: throw IllegalStateException("无法初始化企业根证书信任管理器")
        val keyManagers =
            when {
                clientKeyAlias != null -> terminalKeyManagers(clientKeyAlias)
                requireClientCertificate -> throw IllegalStateException("移动 API 请求缺少终端证书")
                else -> null
            }
        val sslContext = SSLContext.getInstance("TLS").apply { init(keyManagers, arrayOf(trustManager), SecureRandom()) }
        return OkHttpClient
            .Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun trustedBaseUrl(apiOrigin: String): String {
        val uri = URI(apiOrigin)
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()) { "只允许 HTTPS API origin" }
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null) { "API origin 格式无效" }
        require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") { "API 地址必须是 origin" }
        val port = if (uri.port == -1 || uri.port == DEFAULT_HTTPS_PORT) "" else ":${uri.port}"
        return "https://${uri.host.lowercase()}$port/"
    }

    private fun terminalKeyManagers(alias: String): Array<javax.net.ssl.KeyManager> {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        require(keyStore.isKeyEntry(alias)) { "Android Keystore 中没有终端私钥" }
        val chain = keyStore.getCertificateChain(alias)?.filterIsInstance<X509Certificate>() ?: emptyList()
        require(chain.isNotEmpty()) { "Android Keystore 中没有终端证书链" }
        val leaf = chain.first()
        leaf.checkValidity(java.util.Date.from(clock.instant()))
        require(leaf.basicConstraints < 0) { "终端证书不得拥有 CA 权限" }
        require(CLIENT_AUTH_EKU in (leaf.extendedKeyUsage ?: emptyList())) { "终端证书缺少 clientAuth 用途" }
        val managerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, null) }
        require(managerFactory.keyManagers.any { it is javax.net.ssl.X509KeyManager }) { "Android Keystore 未提供客户端证书管理器" }
        return managerFactory.keyManagers
    }

    private companion object {
        private const val DEFAULT_HTTPS_PORT = 443 // hardcode-ok: HTTPS 标准端口
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val CLIENT_AUTH_EKU = "1.3.6.1.5.5.7.3.2"
    }
}

/** 将每个移动 API 请求限制在部署配置的 HTTPS origin，并且只在头部附加内存访问令牌。 */
class OriginBoundAuthInterceptor(
    apiOrigin: String,
    private val accessToken: () -> String?,
) : Interceptor {
    private val expectedOrigin = TrustedHttpClientFactory().trustedBaseUrl(apiOrigin).toHttpUrl()

    fun prepare(request: Request): Request {
        val actual = request.url
        require(
            actual.isHttps &&
                actual.host == expectedOrigin.host &&
                actual.port == expectedOrigin.port &&
                actual.username.isEmpty() &&
                actual.password.isEmpty(),
        ) { "移动 API 请求超出部署 HTTPS origin" }
        require(actual.queryParameterNames.none { it.lowercase() in CREDENTIAL_QUERY_NAMES }) {
            "认证凭据不得放在 URL 查询参数中"
        }
        val token = accessToken()
        require(token == null || (token.isNotBlank() && token.none(Char::isWhitespace) && '\r' !in token && '\n' !in token)) {
            "访问令牌格式无效"
        }
        return request
            .newBuilder()
            .removeHeader(AUTHORIZATION_HEADER)
            .apply { if (token != null) header(AUTHORIZATION_HEADER, "Bearer $token") }
            .build()
    }

    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(prepare(chain.request()))

    private companion object {
        const val AUTHORIZATION_HEADER = "Authorization"
        val CREDENTIAL_QUERY_NAMES = setOf("access_token", "refresh_token", "token", "authorization")
    }
}

object DeploymentTrustConfigProvider {
    fun load(
        context: Context,
        apiOrigin: String,
    ): EnrollmentTrustConfig {
        require(apiOrigin.isNotBlank()) { "部署未提供 EAM API origin" }
        val certificate =
            try {
                context.assets
                    .open(ROOT_CERTIFICATE_ASSET)
                    .bufferedReader(Charsets.US_ASCII)
                    .use { it.readText() }
            } catch (exception: Exception) {
                throw IllegalStateException("部署未提供企业私有根证书", exception)
            }
        return EnrollmentTrustConfig(apiOrigin, certificate)
    }

    private const val ROOT_CERTIFICATE_ASSET = "eam-private-root-ca.pem"
}

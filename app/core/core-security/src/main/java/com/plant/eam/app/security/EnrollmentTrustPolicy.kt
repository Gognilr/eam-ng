package com.plant.eam.app.security

import java.io.ByteArrayInputStream
import java.net.URI
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

private const val DEFAULT_HTTPS_PORT = 443 // hardcode-ok: HTTPS 标准端口

data class EnrollmentTrustConfig(
    val apiOrigin: String,
    val privateRootPem: String?,
)

class EnrollmentTrustPolicy(
    config: EnrollmentTrustConfig,
) {
    val apiOrigin: String = normalizedOrigin(config.apiOrigin)
    val privateRoot: X509Certificate = parseRoot(config.privateRootPem)

    fun validate(scannedOrigin: String): Boolean {
        require(normalizedOrigin(scannedOrigin, allowBasePath = true) == apiOrigin) { "注册二维码地址与部署地址不一致" }
        return true
    }

    private fun parseRoot(pem: String?): X509Certificate {
        if (pem.isNullOrBlank()) throw IllegalStateException("未配置企业私有根证书")
        val certificate =
            try {
                CertificateFactory
                    .getInstance(
                        "X.509",
                    ).generateCertificate(ByteArrayInputStream(pem.toByteArray(Charsets.US_ASCII))) as X509Certificate
            } catch (exception: Exception) {
                throw IllegalArgumentException("企业私有根证书无效", exception)
            }
        require(certificate.basicConstraints >= 0) { "企业信任锚必须是 CA 证书" }
        require(certificate.keyUsage == null || certificate.keyUsage.getOrNull(5) == true) { "企业信任锚不允许签发证书" }
        return certificate
    }

    private fun normalizedOrigin(
        value: String,
        allowBasePath: Boolean = false,
    ): String {
        val uri =
            try {
                URI(value)
            } catch (exception: Exception) {
                throw IllegalArgumentException("部署 HTTPS 地址无效", exception)
            }
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()) { "只允许 HTTPS 部署地址" }
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null) { "部署地址不得包含凭据、查询或片段" }
        require(allowBasePath || uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") { "部署地址必须是 HTTPS origin" }
        val host = uri.host.lowercase()
        val port = if (uri.port == -1 || uri.port == DEFAULT_HTTPS_PORT) "" else ":${uri.port}"
        return "https://$host$port"
    }
}

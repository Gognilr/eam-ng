package com.plant.eam.app.release

import java.net.URI

private const val DEFAULT_HTTPS_PORT = 443 // hardcode-ok: HTTPS 标准端口

data class ReleaseManifest(
    val version: String,
    val downloadUrl: String,
    val sha256: String,
)

data class ReleaseAvailability(
    val available: Boolean,
)

class ReleaseManifestPolicy(
    private val trustedOrigin: String,
) {
    fun evaluate(
        manifest: ReleaseManifest?,
        downloadedSha256: String?,
    ): ReleaseAvailability {
        if (manifest == null) return ReleaseAvailability(false)
        val origin = normalizedOrigin(trustedOrigin)
        require(normalizedOrigin(manifest.downloadUrl) == origin) { "发行清单下载地址超出受信服务地址" }
        require(manifest.version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+"))) { "发行版本格式无效" }
        require(manifest.sha256.matches(Regex("[0-9a-f]{64}"))) { "发行清单 SHA-256 格式无效" }
        require(downloadedSha256 != null && downloadedSha256.matches(Regex("[0-9a-f]{64}")) && downloadedSha256 == manifest.sha256) {
            "下载包 SHA-256 与发行清单不匹配"
        }
        return ReleaseAvailability(true)
    }

    private fun normalizedOrigin(value: String): String {
        val uri = URI(value)
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank()) { "发行地址只允许 HTTPS" }
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null) { "发行地址格式无效" }
        val port = if (uri.port == -1 || uri.port == DEFAULT_HTTPS_PORT) "" else ":${uri.port}"
        return "https://${uri.host.lowercase()}$port"
    }
}

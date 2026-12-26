package com.plant.eam.app.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ResponseBody

/** HTTP 错误只保留状态码和固定动作名，不携带或记录响应正文。 */
class MobileHttpResponseException(
    val statusCode: Int,
    action: String,
    val problemCode: String? = null,
) : IllegalStateException("移动${action}失败（HTTP $statusCode）") {
    val requiresReauthentication: Boolean =
        statusCode == HTTP_UNAUTHORIZED ||
            (statusCode == HTTP_FORBIDDEN && problemCode != "IAM-010")
    val requiresUpgrade: Boolean = statusCode == HTTP_UPGRADE_REQUIRED
    val retryableForSync: Boolean = statusCode == HTTP_TOO_MANY_REQUESTS || statusCode in HTTP_SERVER_ERROR_RANGE
    val requiresRemoteWipe: Boolean = statusCode == HTTP_FORBIDDEN && problemCode == "IAM-010"

    companion object {
        const val HTTP_UNAUTHORIZED = 401 // hardcode-ok: HTTP 协议状态码
        const val HTTP_FORBIDDEN = 403 // hardcode-ok: HTTP 协议状态码
        const val HTTP_UPGRADE_REQUIRED = 426 // hardcode-ok: HTTP 协议状态码
        const val HTTP_TOO_MANY_REQUESTS = 429 // hardcode-ok: HTTP 协议状态码
        private const val HTTP_SERVER_ERROR_MIN = 500 // hardcode-ok: HTTP 5xx 状态码范围
        private const val HTTP_SERVER_ERROR_MAX = 599 // hardcode-ok: HTTP 5xx 状态码范围
        private val HTTP_SERVER_ERROR_RANGE = HTTP_SERVER_ERROR_MIN..HTTP_SERVER_ERROR_MAX

        fun fromResponse(
            statusCode: Int,
            action: String,
            errorBody: ResponseBody?,
        ): MobileHttpResponseException {
            val problemCode =
                errorBody.use { body ->
                    if (statusCode != HTTP_FORBIDDEN || body == null) return@use null
                    runCatching {
                        require(body.contentType()?.subtype == "problem+json")
                        val input = body.byteStream()
                        val buffer = ByteArray(MAX_ERROR_BYTES)
                        var count = 0
                        while (count < buffer.size) {
                            val read = input.read(buffer, count, buffer.size - count)
                            if (read <= 0) break
                            count += read
                        }
                        val root = Json.parseToJsonElement(String(buffer, 0, count, Charsets.UTF_8)).jsonObject
                        require(root["status"]?.jsonPrimitive?.intOrNull == statusCode)
                        root["code"]
                            ?.jsonPrimitive
                            ?.content
                            ?.takeIf { it.matches(Regex("[A-Z]{3}-[0-9]{3}")) }
                    }.getOrNull()
                }
            return MobileHttpResponseException(statusCode, action, problemCode)
        }

        private const val MAX_ERROR_BYTES = 4096
    }
}

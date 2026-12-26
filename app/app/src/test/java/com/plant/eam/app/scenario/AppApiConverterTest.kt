package com.plant.eam.app.scenario

import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.EnrollmentResponse
import com.plant.eam.app.generated.model.IamMobileQuickLoginRequest
import com.plant.eam.app.network.ByteArrayRequestBodyConverterFactory
import com.plant.eam.app.network.KotlinxJsonConverterFactory
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import retrofit2.Converter
import retrofit2.Retrofit
import java.time.OffsetDateTime

@DisplayName("WP-1.17 HTTP 转换：平台 JSON 与文件块使用严格内容类型")
class AppApiConverterTest {
    private val retrofit = Retrofit.Builder().baseUrl("https://eam.plant.invalid/").build()

    @Test
    @DisplayName("快速登录请求只序列化协议字段")
    fun quickLoginJsonContainsOnlyProtocolFields() {
        val factory = KotlinxJsonConverterFactory(Serializer.kotlinxSerializationJson)
        val converter =
            factory.requestBodyConverter(
                IamMobileQuickLoginRequest::class.java,
                emptyArray(),
                emptyArray(),
                retrofit,
            ) as Converter<IamMobileQuickLoginRequest, RequestBody>
        val body =
            requireNotNull(converter.convert(IamMobileQuickLoginRequest("QR", "EAM1:USR:0123456789abcdef0123456789abcdef", "123456")))
        val buffer = Buffer()
        body.writeTo(buffer)
        val json = buffer.readUtf8()
        assertEquals("application/json; charset=utf-8", body.contentType().toString())
        assertTrue(json.contains("credentialType"))
        assertTrue(json.contains("EAM1:USR:0123456789abcdef0123456789abcdef"))
        assertTrue(json.contains("123456"))
        assertTrue(!json.contains("deviceId") && !json.contains("userId"))
    }

    @Test
    @DisplayName("证书续期时点按生成的 OffsetDateTime 类型解码")
    fun enrollmentResponseUsesGeneratedSerializer() {
        val factory = KotlinxJsonConverterFactory(Serializer.kotlinxSerializationJson)
        val converter =
            factory.responseBodyConverter(
                EnrollmentResponse::class.java,
                emptyArray(),
                retrofit,
            ) as Converter<okhttp3.ResponseBody, EnrollmentResponse>
        val body =
            """
            {"deviceNo":"T-1","deviceKind":"EX_PHONE","mode":"SHARED",
             "certificatePem":"leaf","certificateChainPem":"ca","fingerprint":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
             "notAfter":"2027-01-31T00:00:00Z","renewAt":"2027-01-01T00:00:00Z"}
            """.trimIndent().toResponseBody("application/json".toMediaType())
        val result = requireNotNull(converter.convert(body))
        assertEquals("EX_PHONE", result.deviceKind)
        assertEquals("SHARED", result.mode)
        assertEquals(OffsetDateTime.parse("2027-01-01T00:00:00Z"), result.renewAt)
    }

    @Test
    @DisplayName("文件块以 application/octet-stream 原样发送")
    fun fileChunkConverterPreservesBytes() {
        val factory = ByteArrayRequestBodyConverterFactory()
        val converter =
            factory.requestBodyConverter(
                ByteArray::class.java,
                emptyArray(),
                emptyArray(),
                retrofit,
            ) as Converter<ByteArray, RequestBody>
        val bytes = byteArrayOf(0, 1, 2, -1)
        val body = requireNotNull(converter.convert(bytes))
        val buffer = Buffer()
        body.writeTo(buffer)
        assertEquals("application/octet-stream", body.contentType().toString())
        assertTrue(buffer.readByteArray().contentEquals(bytes))
    }
}

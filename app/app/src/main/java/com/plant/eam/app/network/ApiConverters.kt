package com.plant.eam.app.network

import kotlinx.serialization.KSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Converter
import retrofit2.Retrofit
import java.lang.reflect.Type

/** Retrofit 转换器只接受 OpenAPI 生成的 kotlinx.serialization DTO。 */
class KotlinxJsonConverterFactory(
    private val json: Json,
) : Converter.Factory() {
    override fun requestBodyConverter(
        type: Type,
        parameterAnnotations: Array<Annotation>,
        methodAnnotations: Array<Annotation>,
        retrofit: Retrofit,
    ): Converter<Any, RequestBody> {
        val serializer = serializer(type)
        return Converter { value ->
            json.encodeToString(serializer, value).toRequestBody(JSON_MEDIA_TYPE)
        }
    }

    override fun responseBodyConverter(
        type: Type,
        annotations: Array<Annotation>,
        retrofit: Retrofit,
    ): Converter<ResponseBody, *> {
        if (type == Unit::class.java) {
            return Converter { body ->
                body.close()
                Unit
            }
        }
        val serializer = serializer(type)
        return Converter { body -> body.use { json.decodeFromString(serializer, it.string()) } }
    }

    @Suppress("UNCHECKED_CAST")
    private fun serializer(type: Type): KSerializer<Any> {
        require(type is Class<*>) { "移动 API 只允许使用生成的具体 DTO 类型" }
        val companion = type.getField(COMPANION_FIELD).get(null)
        val generated = companion.javaClass.getMethod(SERIALIZER_METHOD).invoke(companion)
        return generated as? KSerializer<Any>
            ?: throw IllegalArgumentException("移动 API 响应类型缺少 kotlinx.serialization serializer")
    }

    private companion object {
        const val COMPANION_FIELD = "Companion"
        const val SERIALIZER_METHOD = "serializer"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

/** 上传分片按同步协议的原始字节和 octet-stream 内容类型发送。 */
class ByteArrayRequestBodyConverterFactory : Converter.Factory() {
    override fun requestBodyConverter(
        type: Type,
        parameterAnnotations: Array<Annotation>,
        methodAnnotations: Array<Annotation>,
        retrofit: Retrofit,
    ): Converter<Any, RequestBody>? {
        if (type != ByteArray::class.java) return null
        return Converter { value ->
            (value as ByteArray).toRequestBody(OCTET_STREAM_MEDIA_TYPE)
        }
    }

    private companion object {
        val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()
    }
}

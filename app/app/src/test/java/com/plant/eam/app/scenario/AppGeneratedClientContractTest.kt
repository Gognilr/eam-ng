package com.plant.eam.app.scenario

import com.plant.eam.app.generated.api.FileUploadControllerApi
import com.plant.eam.app.generated.api.MobileAuthControllerApi
import com.plant.eam.app.generated.api.MobileDeviceControllerApi
import com.plant.eam.app.generated.api.MobileSyncControllerApi
import com.plant.eam.app.generated.infrastructure.Serializer
import com.plant.eam.app.generated.model.DatasetRow
import com.plant.eam.app.generated.model.EnrollmentResponse
import com.plant.eam.app.generated.model.SyncPushRequest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.lang.reflect.ParameterizedType

@DisplayName("WP-1.17 生成客户端：平台 OpenAPI 类型与 API 路径保持同步")
class AppGeneratedClientContractTest {
    @Test
    @DisplayName("证书注册响应暴露服务端终端上下文和续期时点")
    fun enrollmentResponseContainsAuthoritativeTerminalContext() {
        val properties =
            EnrollmentResponse::class.java.declaredFields
                .map { it.name }
                .toSet()
        assertTrue("deviceNo" in properties)
        assertTrue("deviceKind" in properties)
        assertTrue("mode" in properties)
        assertTrue("certificatePem" in properties)
        assertTrue("certificateChainPem" in properties)
        assertTrue("fingerprint" in properties)
        assertTrue("notAfter" in properties)
        assertTrue("renewAt" in properties)
    }

    @Test
    @DisplayName("客户端生成 IAM、同步和文件工作包 API")
    fun requiredPlatformApisAreGenerated() {
        assertMethods(MobileAuthControllerApi::class.java, "quickLogin", "login", "refresh", "logout")
        assertMethods(MobileDeviceControllerApi::class.java, "enroll", "renew", "confirmWiped")
        assertMethods(MobileSyncControllerApi::class.java, "pull", "push", "status")
        assertMethods(FileUploadControllerApi::class.java, "initialize1", "putChunk", "complete1")
    }

    @Test
    @DisplayName("同步上传模型使用 kotlinx JSON 树")
    fun syncOperationModelUsesJsonElement() {
        val operations = SyncPushRequest::class.java.declaredFields.single { it.name == "ops" }
        val collection = operations.genericType as ParameterizedType
        val itemType = collection.actualTypeArguments.single().typeName
        assertTrue(itemType.contains("kotlinx.serialization.json.JsonElement"), itemType)
    }

    @Test
    @DisplayName("下载行任意 JSON 字段保留结构并可序列化")
    fun downloadedRowUsesSerializableJsonTrees() {
        val fields = DatasetRow::class.java.declaredFields.single { it.name == "fields" }
        assertTrue(fields.genericType.typeName.contains("kotlinx.serialization.json.JsonElement"), fields.genericType.typeName)
        val row = DatasetRow(fields = mapOf("name" to JsonPrimitive("pump")))
        val encoded = Serializer.kotlinxSerializationJson.encodeToString(DatasetRow.serializer(), row)
        assertTrue(encoded.contains("name") && encoded.contains("pump"), encoded)
    }

    private fun assertMethods(
        type: Class<*>,
        vararg names: String,
    ) {
        val actual = type.declaredMethods.map { it.name }.toSet()
        names.forEach { assertTrue(it in actual, "${type.simpleName} 缺少生成的 $it 操作") }
    }
}

package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DemoIntegrationTest
@DisplayName("AC-ASSET-012 目录动作实际OpenAPI参数闭合且原因非空，嵌入PG/Springdoc")
class AC_ASSET_012_DirectoryActionContractTest extends DemoScenarioSupport {
    @Test
    @DisplayName("AC-ASSET-012 型号PUT实际契约仅业务字段，缺省标记和JsonNode内部字段不泄漏")
    void modelMaintenanceSchemaOnlyExposesBusinessInputs() throws Exception {
        var response =
                mockMvc.perform(get("/api/v1/openapi.json"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var document = objectMapper.readTree(response);
        var operation = document.path("paths").path("/api/v1/asset/models/{id}").path("put");
        assertThat(operation.path("operationId").asText()).isEqualTo("asset_model_update");
        assertThat(
                        operation
                                .path("requestBody")
                                .path("content")
                                .path("application/json")
                                .path("schema")
                                .path("$ref")
                                .asText())
                .endsWith("/ModelUpdateRequest");
        var schema = document.path("components").path("schemas").path("ModelUpdateRequest");
        assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(schema.path("properties").size()).isEqualTo(4);
        assertThat(schema.path("required").size()).isEqualTo(1);
        assertThat(schema.path("required").get(0).asText()).isEqualTo("version");
        assertThat(schema.path("properties").path("version").path("minimum").asInt(-1)).isZero();
        assertThat(schema.path("properties").path("remark").path("maxLength").asInt())
                .isEqualTo(300);
        for (String field : new String[] {"remark", "attrVersionId"}) {
            assertThat(schema.path("properties").path(field).path("type").toString())
                    .contains("string", "null");
        }
        var values = schema.path("properties").path("commonAttrs");
        assertThat(values.path("type").toString()).contains("object", "null");
        assertThat(values.path("additionalProperties").asBoolean()).isTrue();
        assertThat(values.has("$ref")).isFalse();
        assertThat(values.path("properties").isMissingNode()).isTrue();
    }

    @Test
    void actionSchemasMatchTheHttpValidationContract() throws Exception {
        var response =
                mockMvc.perform(get("/api/v1/openapi.json"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var document = objectMapper.readTree(response);
        var schemas = document.path("components").path("schemas");
        var resources =
                Map.of(
                        "/api/v1/asset/classes/{id}", "ClassificationStateRequest",
                        "/api/v1/asset/classes/{id}/parts/{partId}", "ClassPartStateRequest",
                        "/api/v1/asset/manufacturers/{id}", "ManufacturerStateRequest",
                        "/api/v1/asset/models/{id}", "ModelStateRequest");
        for (var entry : resources.entrySet()) {
            for (String action : new String[] {"enable", "disable"}) {
                String ref =
                        document.path("paths")
                                .path(entry.getKey() + "/actions/" + action)
                                .path("post")
                                .path("requestBody")
                                .path("content")
                                .path("application/json")
                                .path("schema")
                                .path("$ref")
                                .asText();
                assertThat(ref).isNotEmpty();
                var schema = schemas.path(ref.substring(ref.lastIndexOf('/') + 1));
                assertThat(schema.path("properties").path("reason").path("minLength").asInt())
                        .isEqualTo(1);
                assertThat(schema.path("properties").path("reason").path("maxLength").asInt())
                        .isEqualTo(300);
                assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
                assertThat(ref).endsWith("/" + entry.getValue());
                assertThat(schema.path("properties").size()).isEqualTo(2);
                assertThat(schema.path("required").toString()).contains("version", "reason");
                assertThat(schema.path("properties").path("version").path("minimum").asInt(-1))
                        .isZero();
            }
        }
        var binding = schemas.path("BindTemplateRequest");
        assertThat(binding.path("properties").path("reason").path("minLength").asInt())
                .isEqualTo(1);
        assertThat(binding.path("properties").path("reason").path("maxLength").asInt())
                .isEqualTo(300);
        assertThat(binding.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(binding.path("required").size()).isEqualTo(4);
        for (String name : new String[] {"ClassPartCreateRequest", "ClassPartUpdateRequest"}) {
            var schema = schemas.path(name);
            assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
            assertThat(schema.path("properties").size()).isEqualTo(3);
            assertThat(schema.path("required").size()).isEqualTo(3);
        }
    }
}

package com.plant.eam.ops.app;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.support.*;
import org.junit.jupiter.api.*;

@DemoIntegrationTest
class OpsOpenApiModelsTest extends DemoScenarioSupport {
    @Test
    @DisplayName("OpenAPI 运维汇总的同名嵌套 DTO 不合并，导入与反馈动作字段不串型")
    void schemaComponentsRemainSeparated() throws Exception {
        var response =
                mockMvc.perform(get("/api/v1/openapi.json"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var schemas = objectMapper.readTree(response).path("components").path("schemas");
        var props = schemas.path("OpsHealthView").path("properties");
        assertThat(props.path("integrations").path("items").path("$ref").asText())
                .endsWith("/IntegrationOperationalState");
        assertThat(props.path("modules").path("items").path("$ref").asText())
                .endsWith("/FeatureOperationalState");
        assertThat(schemas.path("FeatureOperationalState").path("properties").has("toggleable"))
                .isTrue();
        assertThat(
                        schemas.path("IntegrationOperationalState")
                                .path("properties")
                                .has("consecutiveFailures"))
                .isTrue();
        assertThat(schemas.path("ImportJobAction").path("properties").has("name")).isTrue();
        assertThat(schemas.path("FeedbackActionInfo").path("properties").has("label")).isTrue();
        var layout = schemas.path("PrintVersionSaveRequest").path("properties").path("layout");
        assertThat(layout.path("type").asText()).isEqualTo("object");
        assertThat(layout.has("$ref")).isFalse();
        assertThat(
                        schemas.path("FeedbackCommand")
                                .path("properties")
                                .path("clientLog")
                                .path("type")
                                .asText())
                .isEqualTo("array");
        assertThat(
                        schemas.path("FeedbackView")
                                .path("properties")
                                .path("clientLog")
                                .path("type")
                                .asText())
                .isEqualTo("array");
        assertThat(
                        schemas.path("PrintModelView")
                                .path("properties")
                                .path("model")
                                .path("type")
                                .asText())
                .isEqualTo("object");
    }
}

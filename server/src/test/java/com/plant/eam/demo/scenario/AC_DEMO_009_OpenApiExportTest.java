package com.plant.eam.demo.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DemoIntegrationTest
class AC_DEMO_009_OpenApiExportTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-DEMO-009 OpenAPI 文档导出到前端生成器约定路径")
    void openApiDocumentIsExportedForClientGeneration() throws Exception {
        var response =
                mockMvc.perform(get("/api/v1/openapi.json"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray();
        Path output = Path.of("target", "openapi", "openapi.json");
        Files.createDirectories(output.getParent());
        Files.write(output, response);

        assertThat(Files.size(output)).isPositive();
        assertThat(Files.readString(output)).contains("/api/v1/demo/requests");
    }
}

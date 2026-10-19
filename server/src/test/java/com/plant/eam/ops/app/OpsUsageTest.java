package com.plant.eam.ops.app;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.support.*;
import java.time.*;
import org.junit.jupiter.api.*;

@DemoIntegrationTest
class OpsUsageTest extends DemoScenarioSupport {
    @Test
    @DisplayName("使用统计显式时间窗、可信权限且无身份正文，尚未实现业务指标为不可用而非零")
    void aggregatesNeverFabricateMissingBusinessMetrics() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "ops:usage:view");
        var session = login(users.authorUsername(), users.authorPassword());
        String from = OffsetDateTime.now(clock).minusDays(1).toString(),
                to = OffsetDateTime.now(clock).plusDays(1).toString();
        var body =
                mockMvc.perform(
                                get("/api/v1/ops/usage")
                                        .session(session)
                                        .param("from", from)
                                        .param("to", to))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var result = objectMapper.readTree(body);
        assertThat(result.path("login").path("activeUsers").asLong()).isGreaterThanOrEqualTo(2);
        assertThat(result.path("login").path("loggedInUsers").asLong()).isEqualTo(1);
        assertThat(result.path("businessMetrics").size()).isEqualTo(3);
        for (var metric : result.path("businessMetrics")) {
            assertThat(metric.path("available").asBoolean()).isFalse();
            assertThat(metric.path("value").isNull()).isTrue();
        }
        assertThat(body)
                .doesNotContain(
                        users.authorUsername(),
                        users.authorUserId().toString(),
                        "description",
                        "operatorName");
        mockMvc.perform(
                        get("/api/v1/ops/usage")
                                .session(session)
                                .param("from", to)
                                .param("to", from))
                .andExpect(status().isUnprocessableEntity());
    }
}

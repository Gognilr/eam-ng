package com.plant.eam.integration.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.integration.api.IntegrationConfigCommand;
import com.plant.eam.integration.app.IntegrationConfigurationService;
import com.plant.eam.integration.support.IntegrationTestConfiguration;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.node.ObjectNode;

@DemoIntegrationTest
@Import(IntegrationTestConfiguration.class)
class AC_INTEGRATION_002_InboundSecurityTest extends DemoScenarioSupport {

    @Autowired private IntegrationConfigurationService configurationService;
    @Autowired private MockMvc mockMvc;

    @Test
    @DisplayName("AC-INTEGRATION-002 集成配置隐藏密文，缺失入站验证器时匿名请求被拒绝且不记录认证值")
    void configurationAndInboundLogsDoNotExposeCredentials() throws Exception {
        var users = createDemoUsers();
        UUID operatorId = users.authorUserId();
        String testCredential = "scenario-token-" + UUID.randomUUID();
        var existing =
                configurationService.list().stream()
                        .filter(config -> config.code().equals("ACCESS_CONTROL"))
                        .findFirst()
                        .orElseThrow();
        ObjectNode params = objectMapper.createObjectNode();
        ObjectNode secrets = objectMapper.createObjectNode().put("accessToken", testCredential);
        configurationService.update(
                "ACCESS_CONTROL",
                new IntegrationConfigCommand(true, "ICC_API", params, secrets, existing.version()),
                operatorId);

        UUID viewer = users.authorUserId();
        UUID viewerRole = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into sys.auth_role (id, code, name, builtin, enabled, created_at, updated_at, version) values (?, ?, ?, false, true, current_timestamp, current_timestamp, 0)",
                viewerRole,
                "ROLE_ITG_VIEW_" + viewer.toString().replace("-", ""),
                "集成查看验收角色");
        jdbcTemplate.update(
                "insert into sys.auth_role_permission (role_id, permission_code) values (?, 'ops:integration:view')",
                viewerRole);
        jdbcTemplate.update(
                "insert into sys.auth_user_role (user_id, role_id, valid_from, reason) values (?, ?, current_date, '集成安全场景临时授权')",
                viewer,
                viewerRole);
        var response =
                mockMvc.perform(
                                get("/api/v1/integration/configs")
                                        .with(
                                                user(
                                                        new UserPrincipal(
                                                                viewer,
                                                                null,
                                                                null,
                                                                "scenario-viewer",
                                                                false,
                                                                List.of("ops:integration:view")))))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        String body = response.getContentAsString();
        assertThat(body).contains("\"hasSecrets\":true");
        assertThat(body).doesNotContain(testCredential).doesNotContain("secrets_enc");

        mockMvc.perform(
                        post("/api/v1/integration/inbound/ACCESS_CONTROL/event")
                                .header("X-Scenario-Credential", testCredential)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"event\":\"fixture\"}"))
                .andExpect(status().isUnauthorized());

        String loggedPayload =
                jdbcTemplate.queryForObject(
                        "select coalesce(request_summary::text, '') || coalesce(response_summary::text, '') || coalesce(error, '') from sys.itg_log where integration_code = 'ACCESS_CONTROL' and operation = 'INBOUND_CALLBACK' order by logged_at desc limit 1",
                        String.class);
        assertThat(loggedPayload).contains("bodyBytes").doesNotContain(testCredential);
    }
}

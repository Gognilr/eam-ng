package com.plant.eam.ops.app;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.support.*;
import org.junit.jupiter.api.*;

@DemoIntegrationTest
class OpsHealthAccessTest extends DemoScenarioSupport {
    @Test
    @DisplayName("运维健康汇总及 Actuator 拒绝普通登录人；授权后只返回安全摘要，撤权立即拒绝")
    void runtimeSummaryRequiresCurrentPermissionAndExcludesSecrets() throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(get("/api/v1/ops/health").session(session))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/actuator/health").session(session)).andExpect(status().isForbidden());
        mockMvc.perform(get("/actuator").session(session)).andExpect(status().isForbidden());
        grantUserPermission(users.authorUserId(), "ops:health:view");
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        var response =
                mockMvc.perform(get("/api/v1/ops/health").session(session))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        var json = objectMapper.readTree(response);
        assertThat(json.path("status").asText()).isEqualTo("UP");
        assertThat(json.path("storage").path("volumes").isArray()).isTrue();
        assertThat(json.path("integrations").isArray()).isTrue();
        assertThat(json.path("modules").isArray()).isTrue();
        assertThat(json.path("terminalsAvailable").asBoolean()).isFalse();
        assertThat(response)
                .doesNotContain("rootPath", "params", "secrets", "changedBy", "exception");
        mockMvc.perform(get("/actuator/health").session(session)).andExpect(status().isOk());
        jdbcTemplate.update(
                "delete from sys.auth_role_permission where permission_code=? and role_id in (select r.role_id from sys.iam_user u join sys.org_person_post pp on pp.person_id=u.person_id join sys.auth_post_role r on r.post_id=pp.post_id where u.id=?)",
                "ops:health:view",
                users.authorUserId());
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        mockMvc.perform(get("/api/v1/ops/health").session(session))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/actuator").session(session)).andExpect(status().isForbidden());
    }
}

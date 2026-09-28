package com.plant.eam.authz.management;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@DemoIntegrationTest
@DisplayName("WP-1.4 角色管理接口生命周期")
class AuthzRoleManagementApiTest extends DemoScenarioSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    @DisplayName("角色、岗位、范围规则与用户例外授权通过管理接口维护并保留撤销历史")
    void roleAndAuthorizationLifecycleUsesVersionedAuditedEndpoints() throws Exception {
        DemoUsers manager = createDemoUsers();
        String suffix =
                manager.authorUsername().substring(manager.authorUsername().lastIndexOf('-') + 1);
        UUID managerRoleId =
                jdbcTemplate.queryForObject(
                        "select id from sys.auth_role where code = ?",
                        UUID.class,
                        "ROLE_A_" + suffix);
        jdbcTemplate.update(
                "insert into sys.auth_role_permission (role_id, permission_code) values (?, 'sys:role:edit') on conflict do nothing",
                managerRoleId);
        MockHttpSession session = login(manager.authorUsername(), manager.authorPassword());

        MvcResult createdRole =
                mockMvc.perform(
                                post("/api/v1/authz/roles")
                                        .session(session)
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "code", "ROLE_TEST_" + suffix,
                                                                "name", "临时测试角色",
                                                                "description", "集成测试"))))
                        .andExpect(status().isCreated())
                        .andReturn();
        UUID roleId =
                UUID.fromString(
                        objectMapper
                                .readTree(createdRole.getResponse().getContentAsString())
                                .get("id")
                                .asString());

        mockMvc.perform(
                        put("/api/v1/authz/roles/{id}", roleId)
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        0,
                                                        "name",
                                                        "更新后的测试角色",
                                                        "description",
                                                        "验证乐观锁版本"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        mockMvc.perform(get("/api/v1/authz/permissions").session(session))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$..code").value(org.hamcrest.Matchers.hasItem("sys:role:edit")));

        mockMvc.perform(
                        put("/api/v1/authz/roles/{id}/permissions", roleId)
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        1,
                                                        "permissionCodes",
                                                        List.of("demo:request:view")))))
                .andExpect(status().isOk());

        UUID activePostId =
                jdbcTemplate.queryForObject(
                        "select post_id from sys.org_person_post where person_id = (select person_id from sys.iam_user where id = ?) and end_date is null order by primary_post desc, start_date desc limit 1",
                        UUID.class,
                        manager.authorUserId());
        mockMvc.perform(
                        put("/api/v1/authz/roles/{id}/posts", roleId)
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        2,
                                                        "postIds",
                                                        List.of(activePostId)))))
                .andExpect(status().isOk());

        String scopeRule = objectMapper.writeValueAsString(scopeRulePayload("SELF_ORG_TREE"));
        MvcResult createdRule =
                mockMvc.perform(
                                post("/api/v1/authz/roles/{id}/scope-rules", roleId)
                                        .session(session)
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(scopeRule))
                        .andExpect(status().isCreated())
                        .andReturn();
        UUID ruleId =
                UUID.fromString(
                        objectMapper
                                .readTree(createdRule.getResponse().getContentAsString())
                                .get("id")
                                .asString());
        mockMvc.perform(
                        put("/api/v1/authz/roles/{id}/scope-rules/{ruleId}", roleId, ruleId)
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        objectMapper.writeValueAsString(
                                                scopeRulePayload("SELF_ORG"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));
        mockMvc.perform(
                        delete("/api/v1/authz/roles/{id}/scope-rules/{ruleId}", roleId, ruleId)
                                .queryParam("version", "1")
                                .session(session)
                                .with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/authz/roles/{id}/scope-rules", roleId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].enabled").value(false));

        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
        MvcResult createdAssignment =
                mockMvc.perform(
                                post("/api/v1/authz/user-roles")
                                        .session(session)
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "userId",
                                                                manager.approverUserId(),
                                                                "roleId",
                                                                roleId,
                                                                "validFrom",
                                                                today,
                                                                "reason",
                                                                "例外授权集成测试"))))
                        .andExpect(status().isCreated())
                        .andReturn();
        UUID assignmentId =
                UUID.fromString(
                        objectMapper
                                .readTree(createdAssignment.getResponse().getContentAsString())
                                .get("id")
                                .asString());
        mockMvc.perform(
                        get("/api/v1/authz/user-roles")
                                .queryParam("userId", manager.approverUserId().toString())
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(assignmentId.toString()));
        mockMvc.perform(get("/api/v1/authz/user-roles").session(session))
                .andExpect(status().isOk());
        mockMvc.perform(
                        delete("/api/v1/authz/user-roles/{id}", assignmentId)
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of("version", 0, "reason", "撤销例外授权测试"))))
                .andExpect(status().isNoContent());
        mockMvc.perform(
                        get("/api/v1/authz/user-roles")
                                .queryParam("userId", manager.approverUserId().toString())
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].revokedAt").exists());

        mockMvc.perform(
                        post("/api/v1/authz/simulate")
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "userId",
                                                        manager.authorUserId(),
                                                        "docType",
                                                        "DEMO_REQ"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(manager.authorUserId().toString()));

        mockMvc.perform(
                        delete("/api/v1/authz/roles/{id}", roleId)
                                .queryParam("version", "3")
                                .session(session)
                                .with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/authz/roles/{id}", roleId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.auth_user_role where id = ? and revoked_at is not null",
                                Integer.class,
                                assignmentId))
                .isEqualTo(1);
    }

    private Map<String, Object> scopeRulePayload(String orgScope) {
        return Map.of(
                "version",
                0,
                "access",
                "READ",
                "docTypes",
                List.of("DEMO_REQ"),
                "orgScope",
                orgScope,
                "orgIds",
                List.of(),
                "specialtyScope",
                "ALL",
                "specialtyCodes",
                List.of(),
                "domainScope",
                "ALL",
                "domainCodes",
                List.of(),
                "remark",
                "范围生命周期测试");
    }
}

package com.plant.eam.authz.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
@DisplayName("AC-AUTHZ-005 只读角色可见全厂但不能办理")
class AC_AUTHZ_005_ReadOnlyRoleTest extends AuthzScenarioSupport {

    @Autowired private UserScopeApi userScopeApi;

    @Test
    @DisplayName("全厂只读用户能读取异组织单据，权限变更后不能提交")
    void readOnlyRoleSeesAllOrganizationsAndCannotSubmitAfterSessionRefresh() throws Exception {
        DemoUsers owner = createDemoUsers();
        MockHttpSession ownerSession = login(owner.authorUsername(), owner.authorPassword());
        UUID documentId = createRequest(owner, ownerSession);

        DemoUsers reader = createDemoUsers();
        UUID roleId = authorRoleId(reader);
        UUID organizationId = organizationId(reader.authorUserId());
        authzJdbc.update(
                "update sys.auth_scope_rule set access = 'READ', org_scope = 'ALL' where role_id = ?",
                roleId);
        authzJdbc.update(
                "insert into sys.auth_role_permission (role_id, permission_code) values (?, 'sys:role:edit') on conflict do nothing",
                roleId);
        MockHttpSession readerSession = login(reader.authorUsername(), reader.authorPassword());

        var readScope = userScopeApi.scopeOf(reader.authorUserId(), "DEMO_REQ", false);
        var writeScope = userScopeApi.scopeOf(reader.authorUserId(), "DEMO_REQ", true);

        assertThat(readScope.includes(organizationId)).isTrue();
        assertThat(writeScope.includes(organizationId)).isFalse();

        long roleVersion =
                authzJdbc.queryForObject(
                        "select version from sys.auth_role where id = ?", Long.class, roleId);
        mockMvc.perform(
                        put("/api/v1/authz/roles/{id}/permissions", roleId)
                                .session(readerSession)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        objectMapper.writeValueAsString(
                                                java.util.Map.of(
                                                        "version",
                                                        roleVersion,
                                                        "permissionCodes",
                                                        java.util.List.of(
                                                                "demo:request:view",
                                                                "sys:role:edit")))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/demo/requests/{id}", documentId).session(readerSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions").isEmpty());

        long documentVersion =
                jdbcTemplate.queryForObject(
                        "select version from demo.demo_request where id = ?",
                        Long.class,
                        documentId);
        mockMvc.perform(
                        post("/api/v1/demo/requests/{id}/actions/submit", documentId)
                                .session(readerSession)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        objectMapper.writeValueAsString(
                                                java.util.Map.of(
                                                        "version",
                                                        documentVersion,
                                                        "params",
                                                        java.util.Map.of()))))
                .andExpect(status().isForbidden());
    }
}

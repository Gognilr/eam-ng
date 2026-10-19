package com.plant.eam.asset.scenario;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-012 分类目录真实认证及关联域范围；设备档案仍待验")
class AC_ASSET_012_ClassificationHttpScopeTest extends AuthzScenarioSupport {
    void permission(DemoUsers user) {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:view')",
                authorRoleId(user));
    }

    void scope(DemoUsers user, String domain, String specialty) {
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'READ',ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','SPECIFIED',ARRAY[?]::varchar(32)[],'SPECIFIED',ARRAY[?]::varchar(32)[],0)",
                UUID.randomUUID(),
                authorRoleId(user),
                specialty,
                domain);
    }

    UUID classification(String domain, String specialty) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'范围测试分类',?,?)",
                id,
                "/" + id + "/",
                id.toString(),
                domain,
                specialty);
        return id;
    }

    UUID part(UUID classId, String code, int sort, boolean enabled) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.class_part(id,class_id,code,name,sort,enabled,version) values(?,?,?,'测试部位',?,?,2)",
                id,
                classId,
                code,
                sort,
                enabled);
        return id;
    }

    @Test
    void readsOnlyOwnedPartsInOrderIncludingDisabledRecords() throws Exception {
        var user = createDemoUsers();
        permission(user);
        scope(user, "D-A", "S-A");
        UUID own = classification("D-A", "S-A");
        UUID other = classification("D-B", "S-A");
        UUID first = part(own, "P-A", 10, false);
        UUID second = part(own, "P-B", 20, true);
        part(other, "P-FOREIGN", 0, true);
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/classes/{id}/parts", own).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(first.toString()))
                .andExpect(jsonPath("$[0].classId").value(own.toString()))
                .andExpect(jsonPath("$[0].code").value("P-A"))
                .andExpect(jsonPath("$[0].name").value("测试部位"))
                .andExpect(jsonPath("$[0].sort").value(10))
                .andExpect(jsonPath("$[0].enabled").value(false))
                .andExpect(jsonPath("$[0].version").value(2))
                .andExpect(jsonPath("$[1].id").value(second.toString()));
        mockMvc.perform(get("/api/v1/asset/classes/{id}/parts", other).session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    void distinguishesAuthorizedEmptyDictionaryFromMissingAndForeignParents() throws Exception {
        var user = createDemoUsers();
        permission(user);
        scope(user, "D-A", "S-A");
        UUID own = classification("D-A", "S-A");
        UUID other = classification("D-B", "S-A");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/classes/{id}/parts", own).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
        mockMvc.perform(get("/api/v1/asset/classes/{id}/parts", other).session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/asset/classes/{id}/parts", UUID.randomUUID()).session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    void filtersDomainsAndReturns404ForForeignDetailOrParent() throws Exception {
        var user = createDemoUsers();
        permission(user);
        scope(user, "D-A", "S-A");
        UUID own = classification("D-A", "S-A");
        UUID other = classification("D-B", "S-A");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/classes/tree").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + own + "')]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.id == '" + other + "')]").isEmpty());
        mockMvc.perform(get("/api/v1/asset/classes/{id}", own).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions").isEmpty());
        mockMvc.perform(get("/api/v1/asset/classes/{id}", other).session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        get("/api/v1/asset/classes/tree")
                                .param("parentId", other.toString())
                                .session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    void doesNotCombineDomainsAndSpecialtiesAcrossIndependentGrants() throws Exception {
        var user = createDemoUsers();
        permission(user);
        scope(user, "D-A", "S-A");
        scope(user, "D-B", "S-B");
        UUID allowed = classification("D-B", "S-B");
        UUID forbidden = classification("D-A", "S-B");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/classes/{id}", allowed).session(session))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/asset/classes/{id}", forbidden).session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    void missingOrRevokedScopeDeniesSameAuthenticatedSession() throws Exception {
        var user = createDemoUsers();
        permission(user);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:role:edit')",
                authorRoleId(user));
        UUID id = classification("D-A", "S-A");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/classes/{id}", id).session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/asset/classes/{id}/parts", id).session(session))
                .andExpect(status().isNotFound());
        // 范围变化必须通过authz拥有的管理入口更新授权版本，不能直写表后绕过缓存契约。
        String request =
                objectMapper.writeValueAsString(
                        java.util.Map.of(
                                "version",
                                0,
                                "access",
                                "READ",
                                "docTypes",
                                java.util.List.of("ASSET_CLASS"),
                                "orgScope",
                                "ALL",
                                "orgIds",
                                java.util.List.of(),
                                "specialtyScope",
                                "SPECIFIED",
                                "specialtyCodes",
                                java.util.List.of("S-A"),
                                "domainScope",
                                "SPECIFIED",
                                "domainCodes",
                                java.util.List.of("D-A")));
        String created =
                mockMvc.perform(
                                post("/api/v1/authz/roles/{id}/scope-rules", authorRoleId(user))
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(request))
                        .andDo(
                                result -> {
                                    if (result.getResolvedException() != null) {
                                        throw new AssertionError(
                                                "受控范围管理场景诊断，保留原201断言",
                                                result.getResolvedException());
                                    }
                                })
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        UUID rule = UUID.fromString(objectMapper.readTree(created).get("id").asText());
        part(id, "P-REVOKE", 0, true);
        mockMvc.perform(get("/api/v1/asset/classes/{id}", id).session(session))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/asset/classes/{id}/parts", id).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        mockMvc.perform(
                        delete(
                                        "/api/v1/authz/roles/{id}/scope-rules/{ruleId}",
                                        authorRoleId(user),
                                        rule)
                                .param("version", "0")
                                .session(session)
                                .with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/asset/classes/{id}", id).session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/asset/classes/{id}/parts", id).session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    void revokedPermissionIsRejectedEvenWithExistingScope() throws Exception {
        var user = createDemoUsers();
        permission(user);
        scope(user, "D-A", "S-A");
        UUID id = classification("D-A", "S-A");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/classes/{id}", id).session(session))
                .andExpect(status().isOk());
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:class:view'",
                authorRoleId(user));
        mockMvc.perform(get("/api/v1/asset/classes/{id}", id).session(session))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/asset/classes/{id}/parts", id).session(session))
                .andExpect(status().isForbidden());
    }

    @Test
    void malformedScopeRequestReturns400AndDoesNotWrite() throws Exception {
        var user = createDemoUsers();
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:role:edit')",
                authorRoleId(user));
        var session = login(user.authorUsername(), user.authorPassword());
        long scopesBefore =
                authzJdbc.queryForObject(
                        "select count(*) from sys.auth_scope_rule where role_id=?",
                        Long.class,
                        authorRoleId(user));
        long auditsBefore =
                authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class);
        mockMvc.perform(
                        post("/api/v1/authz/roles/{id}/scope-rules", authorRoleId(user))
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"access\":\"READ\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON-400"));
        org.assertj.core.api.Assertions.assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.auth_scope_rule where role_id=?",
                                Long.class,
                                authorRoleId(user)))
                .isEqualTo(scopesBefore);
        org.assertj.core.api.Assertions.assertThat(
                        authzJdbc.queryForObject("select count(*) from sys.aud_log", Long.class))
                .isEqualTo(auditsBefore);
    }
}

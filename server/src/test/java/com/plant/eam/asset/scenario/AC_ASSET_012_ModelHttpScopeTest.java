package com.plant.eam.asset.scenario;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-012 型号历史目录与分类实时范围，真实IAM/嵌入PG；写入待确认")
class AC_ASSET_012_ModelHttpScopeTest extends AuthzScenarioSupport {
    void setup(DemoUsers user) {
        UUID role = authorRoleId(user);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:view'),(?,'asset:model:edit')",
                role,
                role);
        scope(role, "D-A", "S-A");
        scope(role, "D-B", "S-B");
    }

    void scope(UUID role, String domain, String specialty) {
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'READ',ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','SPECIFIED',ARRAY[?]::varchar(32)[],'SPECIFIED',ARRAY[?]::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                specialty,
                domain);
    }

    UUID classification(String domain, String specialty) {
        UUID root = UUID.randomUUID(), middle = UUID.randomUUID(), leaf = UUID.randomUUID();
        UUID parent = null;
        String path = "/";
        for (int level = 1; level <= 3; level++) {
            UUID id = level == 1 ? root : level == 2 ? middle : leaf;
            path += id + "/";
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,?,?,'历史分类',?,?)",
                    id,
                    parent,
                    path,
                    level,
                    id.toString(),
                    domain,
                    specialty);
            parent = id;
        }
        return leaf;
    }

    UUID model(UUID classification, String number, boolean enabled) {
        UUID manufacturer = UUID.randomUUID(), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.manufacturer(id,name,enabled) values(?,?,false)",
                manufacturer,
                "历史公开厂家" + manufacturer);
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id,enabled,version,common_attrs) values(?,?,?,?,?,7,cast(? as jsonb))",
                id,
                manufacturer,
                number,
                classification,
                enabled,
                "{\"historicValue\":12}");
        return id;
    }

    @Test
    void readsOwnedHistoryAndPaginationButNeverCombinesDifferentGrants() throws Exception {
        var user = createDemoUsers();
        setup(user);
        UUID own = classification("D-A", "S-A"), foreign = classification("D-A", "S-B");
        UUID first = model(own, "A-型号", false),
                second = model(own, "B-型号", true),
                other = model(foreign, "其他型号", true);
        authzJdbc.update("update asset.equip_class set enabled=false where id=?", own);
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(
                        get("/api/v1/asset/models")
                                .param("classId", own.toString())
                                .param("size", "1")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(first.toString()));
        mockMvc.perform(
                        get("/api/v1/asset/models")
                                .param("classId", own.toString())
                                .param("size", "1")
                                .param("page", "2")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(second.toString()));
        mockMvc.perform(get("/api/v1/asset/models/{id}", first).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.classId").value(own.toString()))
                .andExpect(jsonPath("$.version").value(7))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.commonAttrs.historicValue").value(12))
                .andExpect(jsonPath("$.availableActions").isEmpty());
        mockMvc.perform(get("/api/v1/asset/models/{id}", other).session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        get("/api/v1/asset/models")
                                .param("classId", foreign.toString())
                                .session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    void distinguishesEmptyVisibleClassFromMissingAndRejectsInvalidPage() throws Exception {
        var user = createDemoUsers();
        setup(user);
        UUID own = classification("D-A", "S-A");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(
                        get("/api/v1/asset/models")
                                .param("classId", own.toString())
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.items").isEmpty());
        mockMvc.perform(
                        get("/api/v1/asset/models")
                                .param("classId", UUID.randomUUID().toString())
                                .session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/asset/models/{id}", UUID.randomUUID()).session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        get("/api/v1/asset/models")
                                .param("classId", own.toString())
                                .param("size", "501")
                                .session(session))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/asset/models").session(session))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/asset/models").param("classId", "无效UUID").session(session))
                .andExpect(status().isBadRequest());
        mockMvc.perform(
                        get("/api/v1/asset/models")
                                .param("classId", own.toString())
                                .param("page", "无效分页")
                                .session(session))
                .andExpect(status().isBadRequest());
    }

    @Test
    void sameSessionRangeAndPermissionRevocationDeniesHistory() throws Exception {
        var user = createDemoUsers();
        setup(user);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:role:edit')",
                authorRoleId(user));
        UUID own = classification("D-A", "S-A"), id = model(own, "历史型号", true);
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/models/{id}", id).session(session))
                .andExpect(status().isOk());
        var rules =
                authzJdbc.query(
                        "select id from sys.auth_scope_rule where role_id=? and doc_types @> ARRAY['ASSET_CLASS']::varchar(40)[]",
                        (rs, n) -> rs.getObject("id", UUID.class),
                        authorRoleId(user));
        org.assertj.core.api.Assertions.assertThat(rules).hasSize(2);
        for (UUID rule : rules)
            mockMvc.perform(
                            delete(
                                            "/api/v1/authz/roles/{id}/scope-rules/{ruleId}",
                                            authorRoleId(user),
                                            rule)
                                    .param("version", "0")
                                    .session(session)
                                    .with(csrf()))
                    .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/asset/models/{id}", id).session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        get("/api/v1/asset/models")
                                .param("classId", own.toString())
                                .session(session))
                .andExpect(status().isNotFound());
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:model:edit'",
                authorRoleId(user));
        mockMvc.perform(get("/api/v1/asset/models/{id}", id).session(session))
                .andExpect(status().isForbidden());
    }
}

package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-001 位置HTTP真实登录与对象范围接入，旧单据及设备未验")
class AC_ASSET_001_LocationHttpScopeTest extends AuthzScenarioSupport {
    private void grant(DemoUsers user, String access, String orgScope) {
        UUID role = authorRoleId(user);
        for (String permission : new String[] {"asset:location:view", "asset:location:owner"}) {
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    permission);
        }
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,?,ARRAY['ASSET_LOCATION']::varchar(40)[],?,'ALL','ALL',0)",
                UUID.randomUUID(),
                role,
                access,
                orgScope);
    }

    private UUID location(UUID owner) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,name,owner_org_id,effective_owner_org_id) values(?,?,1,'AREA',?,'真实接口测试位置',?,?)",
                id,
                "/" + id + "/",
                id.toString().substring(0, 20),
                owner,
                owner);
        return id;
    }

    @Test
    void realLoginFiltersTreeAndRejectsForeignDetailsAndHistory() throws Exception {
        var user = createDemoUsers();
        grant(user, "WRITE", "SELF_ORG");
        UUID own = location(user.authorOrgId());
        UUID foreign = location(createDemoUsers().authorOrgId());
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/locations/tree").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + own + "')]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.id == '" + foreign + "')]").isEmpty());
        mockMvc.perform(get("/api/v1/asset/locations/{id}", foreign).session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/asset/locations/{id}/owner-history", foreign).session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        get("/api/v1/asset/locations/tree")
                                .param("parentId", foreign.toString())
                                .session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/asset/locations/{id}", own).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[0].code").value("set-owner"));
    }

    @Test
    void realOwnerActionWritesAuditAndHistoryAndRejectsStaleVersion() throws Exception {
        var user = createDemoUsers();
        grant(user, "WRITE", "ALL");
        UUID own = location(user.authorOrgId());
        UUID target = createDemoUsers().authorOrgId();
        var session = login(user.authorUsername(), user.authorPassword());
        String body =
                objectMapper.writeValueAsString(
                        java.util.Map.of("version", 0, "ownerOrgId", target, "reason", "接口验收属地调整"));
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/set-owner", own)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.location.effectiveOwnerOrgId").value(target.toString()))
                .andExpect(jsonPath("$.affectedCount").value(0));
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/set-owner", own)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(body))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/api/v1/asset/locations/{id}/owner-history", own).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].changedBy").value(user.authorUserId().toString()));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action=?",
                                Long.class,
                                own,
                                "asset.location.set-owner"))
                .isEqualTo(1L);
    }

    @Test
    void readOnlyScopeDoesNotExposeOwnerActionAndCannotWrite() throws Exception {
        var user = createDemoUsers();
        grant(user, "READ", "ALL");
        UUID own = location(user.authorOrgId());
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/locations/{id}", own).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions").isEmpty());
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/set-owner", own)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"拒绝只读写入\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/asset/locations/tree")).andExpect(status().isUnauthorized());
    }
}

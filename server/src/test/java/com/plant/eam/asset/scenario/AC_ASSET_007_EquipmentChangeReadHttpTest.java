package com.plant.eam.asset.scenario;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;

@DemoIntegrationTest
@DisplayName("AC-ASSET-007 Q-566变动详情读取；非审批/执行验收")
class AC_ASSET_007_EquipmentChangeReadHttpTest extends AuthzScenarioSupport {
    static final AtomicInteger codes = new AtomicInteger(7200000);

    void authorize(DemoUsers users, boolean allowed) {
        UUID role = authorRoleId(users);
        if (allowed)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:change:view')",
                    role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'READ',ARRAY['EQUIP_CHANGE']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role);
    }

    UUID equipment(String domain) {
        UUID classification = UUID.randomUUID(), equipment = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code) values(?,?,1,?,'变动读取分类','S-A',?)",
                classification,
                "/" + classification + "/",
                classification.toString(),
                domain);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'变动读取设备',?,'S-A',?,'SCRAPPED')",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", codes.incrementAndGet()),
                classification,
                domain);
        return equipment;
    }

    UUID change(UUID equipment, DemoUsers users, String domain) {
        return authzJdbc.queryForObject(
                "insert into asset.equipment_change(doc_no,change_type,equipment_id,equipment_code,equipment_name,owner_org_id,specialty_code,domain_code,reason,applicant_id,applicant_name,applicant_org_id,status_before,rule_versions,source_doc_type,source_doc_id) values(?,'SCRAP',?,'EQ0000001','申请原设备名称',?,'S-A',?,'申请原原因',?,'申请原姓名',?,'STANDBY',?::jsonb,'TEST_SOURCE',?) returning id",
                UUID.class,
                UUID.randomUUID().toString(),
                equipment,
                UUID.randomUUID(),
                domain,
                users.authorUserId(),
                UUID.randomUUID(),
                "{\"originalFlow\":\"saved-v1\"}",
                UUID.randomUUID());
    }

    @Test
    @DisplayName("AC-ASSET-007 仅申请view和申请原READ可读，无设备view也不按设备当前域改写历史")
    void readsOriginalApplication() throws Exception {
        var users = createDemoUsers();
        authorize(users, true);
        UUID equipment = equipment("D-B"), id = change(equipment, users, "D-A");
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(get("/api/v1/asset/changes/{id}", id).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.equipmentId").value(equipment.toString()))
                .andExpect(jsonPath("$.equipmentName").value("申请原设备名称"))
                .andExpect(jsonPath("$.domainCode").value("D-A"))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.changeType").value("SCRAP"))
                .andExpect(jsonPath("$.statusBefore").value("STANDBY"))
                .andExpect(jsonPath("$.reason").value("申请原原因"))
                .andExpect(jsonPath("$.applicantId").value(users.authorUserId().toString()))
                .andExpect(jsonPath("$.applicantName").value("申请原姓名"))
                .andExpect(jsonPath("$.ruleVersions.originalFlow").value("saved-v1"))
                .andExpect(jsonPath("$.sourceDocType").value("TEST_SOURCE"))
                .andExpect(jsonPath("$.executedAt").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.availableActions").isEmpty());
    }

    @Test
    @DisplayName("AC-ASSET-007 即使设备在可见域，申请原域在外仍404；不存在也404")
    void rejectsInvisibleAndMissingApplication() throws Exception {
        var users = createDemoUsers();
        authorize(users, true);
        UUID foreign = change(equipment("D-A"), users, "D-B");
        var session = login(users.authorUsername(), users.authorPassword());
        for (UUID id : List.of(foreign, UUID.randomUUID()))
            mockMvc.perform(get("/api/v1/asset/changes/{id}", id).session(session))
                    .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("AC-ASSET-007 实际范围管理撤销后同会话详情读取404")
    void rejectsAfterActualScopeRevocation() throws Exception {
        var users = createDemoUsers();
        authorize(users, true);
        UUID role = authorRoleId(users);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:role:edit')",
                role);
        UUID rule =
                authzJdbc.queryForObject(
                        "select id from sys.auth_scope_rule where role_id=? and doc_types @> ARRAY['EQUIP_CHANGE']::varchar(40)[]",
                        UUID.class,
                        role);
        UUID id = change(equipment("D-A"), users, "D-A");
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(get("/api/v1/asset/changes/{id}", id).session(session))
                .andExpect(status().isOk());
        mockMvc.perform(
                        delete("/api/v1/authz/roles/{id}/scope-rules/{ruleId}", role, rule)
                                .param("version", "0")
                                .session(session)
                                .with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/asset/changes/{id}", id).session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("AC-ASSET-007 有申请范围但缺change:view仍403")
    void rejectsMissingPermission() throws Exception {
        var users = createDemoUsers();
        authorize(users, false);
        UUID id = change(equipment("D-A"), users, "D-A");
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(get("/api/v1/asset/changes/{id}", id).session(session))
                .andExpect(status().isForbidden());
    }
}

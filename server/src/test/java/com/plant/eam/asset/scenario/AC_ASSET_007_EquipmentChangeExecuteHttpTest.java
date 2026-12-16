package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;

@DemoIntegrationTest
@DisplayName("AC-ASSET-007 设备变动申请执行：APPROVED→DONE、执行时间、状态履历")
class AC_ASSET_007_EquipmentChangeExecuteHttpTest extends AuthzScenarioSupport {
    static final AtomicInteger codes = new AtomicInteger(7500000);

    DemoUsers users;
    UUID role;
    MockHttpSession session;

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void users() throws Exception {
        users = createDemoUsers();
        role = authorRoleId(users);
    }

    void grant(String permissionCode) {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                role,
                permissionCode);
    }

    void scopeRule(String access, String docType, String domain) {
        authzJdbc.update(
                "insert into"
                        + " sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version)"
                        + " values(?,?,?,ARRAY[?]::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY[?]::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                access,
                docType,
                domain);
    }

    UUID equipment(UUID ownerOrg) {
        UUID classification = UUID.randomUUID(), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code)"
                        + " values(?,?,1,?,'变动申请分类','S-A','D-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into"
                        + " asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,owner_org_id)"
                        + " values(?,?,'变动申请设备',?,'S-A','D-A','STANDBY',?)",
                id,
                String.format(Locale.ROOT, "EQ%07d", codes.incrementAndGet()),
                classification,
                ownerOrg);
        return id;
    }

    UUID change(String status) {
        return authzJdbc.queryForObject(
                "insert into"
                        + " asset.equipment_change(doc_no,status,change_type,equipment_id,equipment_code,equipment_name,owner_org_id,from_owner_org_id,specialty_code,domain_code,reason,status_before,applicant_id,applicant_name,applicant_org_id,version,rule_versions)"
                        + " values(?,?,?,?,'EQ0000001','申请原设备名称',?,?,'S-A','D-A','申请原原因','STANDBY',?,'申请原姓名',?,0,jsonb_build_object('ASSET_CHANGE_FLOW',(select"
                        + " v.id from sys.rule_set s join sys.rule_set_version v on v.rule_set_id=s.id"
                        + " where s.type_code='ASSET_CHANGE_FLOW' and v.status='PUBLISHED' limit 1)))"
                        + " returning id",
                UUID.class,
                UUID.randomUUID().toString(),
                status,
                "SEAL",
                equipment(users.authorOrgId()),
                users.authorOrgId(),
                users.authorOrgId(),
                users.authorUserId(),
                users.authorOrgId());
    }

    org.springframework.test.web.servlet.ResultActions action(UUID id, String name, String json)
            throws Exception {
        return mockMvc.perform(
                post("/api/v1/asset/changes/{id}/actions/{name}", id, name)
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(json));
    }

    String statusOf(UUID id) {
        return authzJdbc.queryForObject(
                "select status from asset.equipment_change where id=?", String.class, id);
    }

    long versionOf(UUID id) {
        return authzJdbc.queryForObject(
                "select version from asset.equipment_change where id=?", Long.class, id);
    }

    OffsetDateTime executedAtOf(UUID id) {
        return authzJdbc.queryForObject(
                "select executed_at from asset.equipment_change where id=?",
                OffsetDateTime.class,
                id);
    }

    List<String> transitionsOf(UUID id) {
        return authzJdbc.queryForList(
                "select from_state||'>'||to_state from sys.lc_state_log where"
                        + " doc_type='EQUIP_CHANGE' and doc_id=? order by occurred_at",
                String.class,
                id);
    }

    @Test
    @DisplayName("AC-ASSET-007 执行已批准申请：APPROVED→DONE、写执行时间与状态履历、审计")
    void executesApprovedChange() throws Exception {
        users();
        grant("asset:change:view");
        grant("asset:change:apply");
        grant("asset:change:execute");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        scopeRule("WRITE", "EQUIPMENT", "D-A");
        UUID id = change("APPROVED");
        session = login(users.authorUsername(), users.authorPassword());
        action(id, "execute", "{\"version\":0,\"executedAt\":\"2026-10-20T10:30:00+09:00\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.availableActions").isEmpty());
        assertThat(statusOf(id)).isEqualTo("DONE");
        assertThat(versionOf(id)).isEqualTo(1);
        assertThat(executedAtOf(id)).isNotNull();
        assertThat(transitionsOf(id)).contains("APPROVED>DONE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and"
                                        + " action='asset.change.execute'",
                                Integer.class,
                                id))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-007 执行拒绝：非APPROVED 409(ASSET-029)、过期版本409")
    void rejectsExecuteOnWrongStatusAndStaleVersion() throws Exception {
        users();
        grant("asset:change:view");
        grant("asset:change:apply");
        grant("asset:change:execute");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        scopeRule("WRITE", "EQUIPMENT", "D-A");
        UUID draft = change("DRAFT");
        UUID approved = change("APPROVED");
        session = login(users.authorUsername(), users.authorPassword());
        action(draft, "execute", "{\"version\":0,\"executedAt\":\"2026-10-20T10:30:00+09:00\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-029"));
        action(approved, "execute", "{\"version\":9,\"executedAt\":\"2026-10-20T10:30:00+09:00\"}")
                .andExpect(status().isConflict());
        assertThat(statusOf(draft)).isEqualTo("DRAFT");
        assertThat(statusOf(approved)).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("AC-ASSET-007 执行缺执行时间400")
    void requiresExecutedAt() throws Exception {
        users();
        grant("asset:change:view");
        grant("asset:change:apply");
        grant("asset:change:execute");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        scopeRule("WRITE", "EQUIPMENT", "D-A");
        UUID id = change("APPROVED");
        session = login(users.authorUsername(), users.authorPassword());
        action(id, "execute", "{\"version\":0}").andExpect(status().isBadRequest());
        assertThat(statusOf(id)).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("AC-ASSET-007 执行缺权限403")
    void requiresExecutePermission() throws Exception {
        users();
        grant("asset:change:view");
        grant("asset:change:apply");
        scopeRule("WRITE", "EQUIP_CHANGE", "D-A");
        scopeRule("WRITE", "EQUIPMENT", "D-A");
        UUID id = change("APPROVED");
        session = login(users.authorUsername(), users.authorPassword());
        action(id, "execute", "{\"version\":0,\"executedAt\":\"2026-10-20T10:30:00+09:00\"}")
                .andExpect(status().isForbidden());
        assertThat(statusOf(id)).isEqualTo("APPROVED");
    }
}

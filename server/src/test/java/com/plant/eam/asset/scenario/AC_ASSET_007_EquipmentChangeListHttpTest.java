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
@DisplayName("AC-ASSET-007 变动列表SQL范围过滤与分页")
class AC_ASSET_007_EquipmentChangeListHttpTest extends AuthzScenarioSupport {
    static final AtomicInteger codes = new AtomicInteger(7200000);

    void authorize(DemoUsers users, boolean allowed) {
        UUID role = authorRoleId(users);
        if (allowed)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code)"
                        + " values(?,'asset:change:view')",
                    role);
        authzJdbc.update(
                "insert into"
                    + " sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version)"
                    + " values(?,?,'READ',ARRAY['EQUIP_CHANGE']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role);
    }

    UUID equipment(String domain) {
        UUID classification = UUID.randomUUID(), equipment = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code)"
                    + " values(?,?,1,?,'变动读取分类','S-A',?)",
                classification,
                "/" + classification + "/",
                classification.toString(),
                domain);
        authzJdbc.update(
                "insert into"
                    + " asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status)"
                    + " values(?,?,'变动读取设备',?,'S-A',?,'SCRAPPED')",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", codes.incrementAndGet()),
                classification,
                domain);
        return equipment;
    }

    UUID change(UUID equipment, DemoUsers users, String domain) {
        return authzJdbc.queryForObject(
                "insert into"
                    + " asset.equipment_change(doc_no,change_type,equipment_id,equipment_code,equipment_name,owner_org_id,specialty_code,domain_code,reason,applicant_id,applicant_name,applicant_org_id,status_before,rule_versions,source_doc_type,source_doc_id)"
                    + " values(?,'SCRAP',?,'EQ0000001','申请原设备名称',?,'S-A',?,'申请原原因',?,'申请原姓名',?,'STANDBY',?::jsonb,'TEST_SOURCE',?)"
                    + " returning id",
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

    UUID application(DemoUsers users, UUID owner, String specialty, String domain, String number) {
        UUID id = change(equipment(domain), users, domain);
        authzJdbc.update(
                "update asset.equipment_change set owner_org_id=?,specialty_code=?,doc_no=? where"
                    + " id=?",
                owner,
                specialty,
                number,
                id);
        return id;
    }

    @Test
    @DisplayName("AC-ASSET-007 同grant三维联合授权，SQL先过滤后计数分页且不取设备当前归属")
    void filtersBeforeCountingAndPagingWithoutMixingGrants() throws Exception {
        var users = createDemoUsers();
        authorize(users, true);
        UUID role = authorRoleId(users);
        authzJdbc.update(
                "update sys.auth_scope_rule set org_scope='SPECIFIED',org_ids=ARRAY[?]::uuid[]"
                    + " where role_id=? and 'EQUIP_CHANGE'=any(doc_types)",
                users.authorOrgId(),
                role);
        authzJdbc.update(
                "insert into"
                    + " sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,org_ids,specialty_scope,specialty_codes,domain_scope,domain_codes,version)"
                    + " values(?,?,'READ',ARRAY['EQUIP_CHANGE']::varchar(40)[],'SPECIFIED',ARRAY[?]::uuid[],'SPECIFIED',ARRAY['S-B']::varchar(32)[],'SPECIFIED',ARRAY['D-B']::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                organizationId(users.approverUserId()));
        UUID first = application(users, users.authorOrgId(), "S-A", "D-A", "LIST-1");
        UUID second =
                application(users, organizationId(users.approverUserId()), "S-B", "D-B", "LIST-2");
        application(users, users.authorOrgId(), "S-B", "D-B", "000-hidden-1");
        application(users, organizationId(users.approverUserId()), "S-A", "D-A", "000-hidden-2");
        application(users, users.authorOrgId(), "S-A", "D-B", "000-hidden-3");
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(
                        get("/api/v1/asset/changes")
                                .param("page", "1")
                                .param("size", "1")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(first.toString()))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(1));
        mockMvc.perform(
                        get("/api/v1/asset/changes")
                                .param("page", "2")
                                .param("size", "1")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(second.toString()));
        mockMvc.perform(
                        get("/api/v1/asset/changes")
                                .param("page", "3")
                                .param("size", "1")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    @DisplayName("AC-ASSET-007 无grant列表为空，总数不泄露")
    void returnsEmptyWithoutGrants() throws Exception {
        var users = createDemoUsers();
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code)"
                    + " values(?,'asset:change:view')",
                authorRoleId(users));
        application(users, users.authorOrgId(), "S-A", "D-A", UUID.randomUUID().toString());
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(get("/api/v1/asset/changes").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.size").value(20));
    }

    @Test
    @DisplayName("AC-ASSET-007 无查看权限403，非法页码和大小400")
    void rejectsMissingPermissionAndInvalidPage() throws Exception {
        var denied = createDemoUsers();
        var deniedSession = login(denied.authorUsername(), denied.authorPassword());
        mockMvc.perform(get("/api/v1/asset/changes").session(deniedSession))
                .andExpect(status().isForbidden());
        var users = createDemoUsers();
        authorize(users, true);
        var session = login(users.authorUsername(), users.authorPassword());
        for (String[] input :
                List.of(
                        new String[] {"0", "20"},
                        new String[] {"1", "0"},
                        new String[] {"1", "501"}))
            mockMvc.perform(
                            get("/api/v1/asset/changes")
                                    .param("page", input[0])
                                    .param("size", input[1])
                                    .session(session))
                    .andExpect(status().isBadRequest());
    }
}

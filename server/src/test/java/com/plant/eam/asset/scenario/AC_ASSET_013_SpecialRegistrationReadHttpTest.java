package com.plant.eam.asset.scenario;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;

@DemoIntegrationTest
@DisplayName("AC-ASSET-013 Q-561原登记HTTP读取；非登记写入或检验联调")
class AC_ASSET_013_SpecialRegistrationReadHttpTest extends AuthzScenarioSupport {
    static final AtomicInteger codes = new AtomicInteger(7100000);

    void authorize(DemoUsers users, boolean allowed) {
        UUID role = authorRoleId(users);
        if (allowed)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:edit')",
                    role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'READ',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role);
    }

    UUID equipment(String domain) {
        UUID classification = UUID.randomUUID(), equipment = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code) values(?,?,1,?,'登记读取分类','S-A',?)",
                classification,
                "/" + classification + "/",
                classification.toString(),
                domain);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'登记读取设备',?,'S-A',?,'SCRAPPED')",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", codes.incrementAndGet()),
                classification,
                domain);
        return equipment;
    }

    UUID registration(UUID equipment) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.special_equipment_reg(id,equipment_id,reg_cert_no,last_inspection_date,inspection_cycle_months,next_inspection_date,next_date_manual,attrs,attr_version_id) values(?,?,'TEST-CERT','2024-01-31',12,'2025-03-07',true,?::jsonb,?)",
                id,
                equipment,
                "{\"saved\":\"登记原参数\"}",
                UUID.randomUUID());
        return id;
    }

    @Test
    @DisplayName("AC-ASSET-013 仅edit和设备READ可读历史原登记，不因当前父标记false或报废隐藏")
    void readsOriginalRegistration() throws Exception {
        var users = createDemoUsers();
        authorize(users, true);
        UUID equipment = equipment("D-A"), id = registration(equipment);
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/special-reg", equipment)
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.equipmentId").value(equipment.toString()))
                .andExpect(jsonPath("$.regCertNo").value("TEST-CERT"))
                .andExpect(jsonPath("$.lastInspectionDate").value("2024-01-31"))
                .andExpect(jsonPath("$.nextInspectionDate").value("2025-03-07"))
                .andExpect(jsonPath("$.nextDateManual").value(true))
                .andExpect(jsonPath("$.attrs.saved").value("登记原参数"))
                .andExpect(jsonPath("$.inspectionOrg").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.version").value(0));
    }

    @Test
    @DisplayName("AC-ASSET-013 无登记/缺父/域外均404，不泄漏域外登记")
    void rejectsMissingOrInvisibleRegistration() throws Exception {
        var users = createDemoUsers();
        authorize(users, true);
        UUID empty = equipment("D-A"), foreign = equipment("D-B");
        registration(foreign);
        var session = login(users.authorUsername(), users.authorPassword());
        for (UUID id : List.of(empty, foreign, UUID.randomUUID()))
            mockMvc.perform(get("/api/v1/asset/equipments/{id}/special-reg", id).session(session))
                    .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("AC-ASSET-013 有设备READ但缺edit仍403")
    void rejectsMissingPermission() throws Exception {
        var users = createDemoUsers();
        authorize(users, false);
        UUID equipment = equipment("D-A");
        registration(equipment);
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/special-reg", equipment)
                                .session(session))
                .andExpect(status().isForbidden());
    }
}

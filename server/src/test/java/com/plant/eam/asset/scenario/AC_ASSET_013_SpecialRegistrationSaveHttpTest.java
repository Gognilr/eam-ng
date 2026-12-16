package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.*;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-013 特种设备登记PUT真实IAM/范围/保存服务接入；非检验联动")
class AC_ASSET_013_SpecialRegistrationSaveHttpTest extends AuthzScenarioSupport {
    static final AtomicInteger codes = new AtomicInteger(7500000);
    UUID equipment, foreign, role;
    MockHttpSession session;

    void fixture(String access, boolean edit, boolean special) throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        if (edit)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:edit')",
                    role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                access);
        equipment = equipment("D-A", special);
        foreign = equipment("D-B", true);
        session = login(users.authorUsername(), users.authorPassword());
    }

    UUID equipment(String domain, boolean special) {
        UUID classification = UUID.randomUUID(), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code) values(?,?,1,?,'登记保存HTTP分类','S-A',?)",
                classification,
                "/" + classification + "/",
                classification.toString(),
                domain);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'登记保存HTTP设备',?,'S-A',?,'SCRAPPED')",
                id,
                String.format(Locale.ROOT, "EQ%07d", codes.incrementAndGet()),
                classification,
                domain);
        if (special)
            authzJdbc.update(
                    "update asset.equipment set special_equipment=true,se_kind_code=? where id=?",
                    id.toString().replace("-", ""),
                    id);
        return id;
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    org.springframework.test.web.servlet.ResultActions save(UUID id, String json) throws Exception {
        return mockMvc.perform(
                put("/api/v1/asset/equipments/{id}/special-reg", id)
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(json));
    }

    void unchanged() {
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.special_equipment_reg where equipment_id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?",
                                Integer.class,
                                equipment))
                .isZero();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-013 实际PUT新增登记：返回原登记、父版本递增、BUSINESS审计")
    void savesRegistrationOverHttp() throws Exception {
        fixture("WRITE", true, true);
        save(
                        equipment,
                        "{\"version\":0,\"regCertNo\":\"CERT-HTTP\",\"lastInspectionDate\":\"2020-01-15\",\"inspectionCycleMonths\":12,\"nextDateManual\":false}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.equipmentId").value(equipment.toString()))
                .andExpect(jsonPath("$.regCertNo").value("CERT-HTTP"))
                .andExpect(jsonPath("$.inspectionCycleMonths").value(12))
                .andExpect(jsonPath("$.nextInspectionDate").value("2021-01-15"))
                .andExpect(jsonPath("$.version").value(0));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.special_equipment_reg where equipment_id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.equipment.save-special-registration'",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-013 非法信封：缺body/缺version/非整数/未知字段/attrs非对象均400不写")
    void rejectsInvalidEnvelope() throws Exception {
        fixture("WRITE", true, true);
        mockMvc.perform(
                        put("/api/v1/asset/equipments/{id}/special-reg", equipment)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json"))
                .andExpect(status().isBadRequest());
        for (String json :
                List.of(
                        "{}",
                        "{\"version\":0.5}",
                        "{\"version\":\"0\"}",
                        "{\"version\":0,\"actorId\":\"" + UUID.randomUUID() + "\"}",
                        "{\"version\":0,\"attrs\":[]}")) {
            save(equipment, json).andExpect(status().isBadRequest());
        }
        unchanged();
    }

    @Test
    @DisplayName("AC-ASSET-013 缺edit 403、仅READ 404、域外设备404，均不写")
    void rejectsPermissionScopeAndForeignDomain() throws Exception {
        fixture("WRITE", false, true);
        save(equipment, "{\"version\":0}").andExpect(status().isForbidden());
        unchanged();
        SecurityContextHolder.clearContext();
        fixture("READ", true, true);
        save(equipment, "{\"version\":0}").andExpect(status().isNotFound());
        unchanged();
        SecurityContextHolder.clearContext();
        fixture("WRITE", true, true);
        save(foreign, "{\"version\":0}").andExpect(status().isNotFound());
        unchanged();
    }

    @Test
    @DisplayName("AC-ASSET-013 过期父版本409，登记/父/审计不变")
    void rejectsStaleParentVersion() throws Exception {
        fixture("WRITE", true, true);
        save(equipment, "{\"version\":1}").andExpect(status().isConflict());
        unchanged();
    }

    @Test
    @DisplayName("AC-ASSET-013 未标记特种设备409(ASSET-027)，不写")
    void rejectsUnmarkedEquipment() throws Exception {
        fixture("WRITE", true, false);
        save(equipment, "{\"version\":0}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-027"));
        unchanged();
    }

    @Test
    @DisplayName("AC-ASSET-013 非法日期422(ASSET-026)，不写")
    void rejectsInvalidDates() throws Exception {
        fixture("WRITE", true, true);
        save(
                        equipment,
                        "{\"version\":0,\"lastInspectionDate\":\"2020-01-15\",\"inspectionCycleMonths\":0}")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ASSET-026"));
        unchanged();
    }

    @Test
    @DisplayName("AC-ASSET-013 模板已配无发布版409(ASSET-028)，不写")
    void rejectsTemplateWithoutPublishedVersion() throws Exception {
        fixture("WRITE", true, true);
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,'登记保存HTTP无版本','无版本模板','SE_REG',?,true)",
                UUID.randomUUID(),
                equipment.toString().replace("-", ""));
        save(equipment, "{\"version\":0,\"attrs\":{}}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-028"));
        unchanged();
    }
}

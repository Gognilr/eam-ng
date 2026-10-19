package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.spi.LocationUsageGuard;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@Import(AC_ASSET_003_LocationEquipmentOccupancyTest.OtherBusinessAllows.class)
@DisplayName("AC-ASSET-003 实际设备占用阻止位置停用；其他业务守卫受控，不是真实工单")
class AC_ASSET_003_LocationEquipmentOccupancyTest extends AuthzScenarioSupport {
    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    @TestConfiguration
    static class OtherBusinessAllows {
        @Bean
        LocationUsageGuard controlledOtherBusiness() {
            return id -> true;
        }
    }

    UUID location;
    MockHttpSession session;

    @BeforeEach
    void prepare() throws Exception {
        var user = createDemoUsers();
        for (String permission : new String[] {"asset:location:view", "asset:location:edit"})
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    authorRoleId(user),
                    permission);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'WRITE',ARRAY['ASSET_LOCATION']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                authorRoleId(user));
        location = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,name,tag_no) values(?,?,1,'TAG',?,'占用测试位置',?)",
                location,
                "/" + location + "/",
                location.toString().substring(0, 20),
                "TEST-" + location.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT));
        session = login(user.authorUsername(), user.authorPassword());
    }

    UUID install(String status) {
        UUID classification = UUID.randomUUID(), equipment = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'占用测试分类','OTHER_DOMAIN','OTHER_SPECIALTY')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,location_id,use_status) values(?,'EQ0000001','范围外安装设备',?,'OTHER_SPECIALTY','OTHER_DOMAIN',?,?)",
                equipment,
                classification,
                location,
                status);
        return equipment;
    }

    @ParameterizedTest
    @ValueSource(strings = {"RUNNING", "IDLE", "SCRAPPED"})
    void installedEquipmentBlocksDisableRegardlessOfStatusOrEquipmentVisibility(String status)
            throws Exception {
        install(status);
        long before =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where module_code='asset'", Long.class);
        mockMvc.perform(get("/api/v1/asset/locations/{id}", location).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions[?(@.code == 'disable')]").isEmpty());
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/disable", location)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"停用申请\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-007"));
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from asset.location where id=?",
                                String.class,
                                location))
                .isEqualTo("ACTIVE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.location where id=?",
                                Integer.class,
                                location))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where module_code='asset'",
                                Long.class))
                .isEqualTo(before);
    }

    @Test
    void actualDetachAllowsOtherGuardsToDecide() throws Exception {
        UUID equipment = install("RUNNING");
        authzJdbc.update("update asset.equipment set location_id=null where id=?", equipment);
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/disable", location)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"已拆下\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void equipmentIntroducedAfterAuditRollsBackDisableAndNewAudit() throws Exception {
        long before =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where module_code='asset'", Long.class);
        AuditApi target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(audit);
        doAnswer(
                        call -> {
                            Object result = call.callRealMethod();
                            install("RUNNING");
                            return result;
                        })
                .when(target)
                .log(org.mockito.ArgumentMatchers.any());
        mockMvc.perform(
                        post("/api/v1/asset/locations/{id}/actions/disable", location)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"停用评估\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-007"));
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from asset.location where id=?",
                                String.class,
                                location))
                .isEqualTo("ACTIVE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.location where id=?",
                                Integer.class,
                                location))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment where location_id=?",
                                Long.class,
                                location))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where module_code='asset'",
                                Long.class))
                .isEqualTo(before);
    }
}

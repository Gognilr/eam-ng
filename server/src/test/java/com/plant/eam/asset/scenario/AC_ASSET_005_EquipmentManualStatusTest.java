package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-005 手工使用/技术状态与保留边界")
class AC_ASSET_005_EquipmentManualStatusTest extends AuthzScenarioSupport {
    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    static final AtomicInteger sequence = new AtomicInteger();

    void authorize(DemoUsers user, String access, boolean record) {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view')",
                authorRoleId(user));
        if (record)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:status')",
                    authorRoleId(user));
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                authorRoleId(user),
                access);
    }

    UUID equipment() {
        UUID id = UUID.randomUUID(), classification = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'履历测试分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'测试设备',?,'S-A','D-A','RUNNING')",
                id,
                String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                classification);
        return id;
    }

    @ParameterizedTest
    @ValueSource(strings = {"use", "tech"})
    void changesStatusAndWritesHistory(String kind) throws Exception {
        var user = createDemoUsers();
        authorize(user, "WRITE", true);
        UUID id = equipment();
        var session = login(user.authorUsername(), user.authorPassword());
        String target = "use".equals(kind) ? "STANDBY" : "DEFECTIVE";
        mockMvc.perform(
                        post("/api/v1/asset/equipments/{id}/actions/set-" + kind + "-status", id)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        "{\"version\":0,\"status\":\""
                                                + target
                                                + "\",\"reason\":\"现场评定\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.useStatus").value("use".equals(kind) ? target : "RUNNING"))
                .andExpect(jsonPath("$.techStatus").value("tech".equals(kind) ? target : "GOOD"));
        var row =
                authzJdbc.queryForMap(
                        "select * from asset.equipment_event where equipment_id=?", id);
        assertThat(row.get("event_type"))
                .isEqualTo("use".equals(kind) ? "USE_STATUS" : "TECH_STATUS");
        assertThat(row.get("description")).isEqualTo("现场评定");
        assertThat(row.get("operator_id")).isNotNull();
        assertThat(row.get("source_doc_id")).isNull();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action=?",
                                Long.class,
                                id,
                                "asset.equipment.set-" + kind + "-status"))
                .isEqualTo(1L);
    }

    void unchanged(UUID id, long audits) {
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where equipment_id=?",
                                Long.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?", Long.class, id))
                .isEqualTo(audits);
    }

    org.springframework.test.web.servlet.ResultActions submit(
            UUID id, org.springframework.mock.web.MockHttpSession session, String kind, String body)
            throws Exception {
        return mockMvc.perform(
                post("/api/v1/asset/equipments/{id}/actions/set-" + kind + "-status", id)
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(body));
    }

    @ParameterizedTest
    @CsvSource({
        "RUNNING,SEALED",
        "RUNNING,PENDING_SCRAP",
        "RUNNING,SCRAPPED",
        "SEALED,RUNNING",
        "PENDING_SCRAP,RUNNING",
        "SCRAPPED,RUNNING",
        "RUNNING,RUNNING"
    })
    void approvalStatesAndSameUseCannotWrite(String old, String target) throws Exception {
        var user = createDemoUsers();
        authorize(user, "WRITE", true);
        UUID id = equipment();
        authzJdbc.update("update asset.equipment set use_status=? where id=?", old, id);
        var session = login(user.authorUsername(), user.authorPassword());
        long audits =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where doc_id=?", Long.class, id);
        submit(
                        id,
                        session,
                        "use",
                        "{\"version\":0,\"status\":\"" + target + "\",\"reason\":\"人工调整\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-021"));
        unchanged(id, audits);
        assertThat(
                        authzJdbc.queryForObject(
                                "select use_status from asset.equipment where id=?",
                                String.class,
                                id))
                .isEqualTo(old);
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.availableActions.length()")
                                .value("RUNNING".equals(old) ? 2 : 1));
    }

    @Test
    void authorizedCurrentArchiveOffersManualUseActionWithoutChangingTechnicalCondition()
            throws Exception {
        var user = createDemoUsers();
        authorize(user, "WRITE", true);
        UUID id = equipment();
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.useStatus").value("RUNNING"))
                .andExpect(
                        jsonPath("$.availableActions[*].code")
                                .value(org.hamcrest.Matchers.hasItem("set-use-status")));
        submit(id, session, "use", "{\"version\":0,\"status\":\"STANDBY\",\"reason\":\"合成转备用\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.useStatus").value("STANDBY"))
                .andExpect(jsonPath("$.techStatus").value("GOOD"));
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.useStatus").value("STANDBY"))
                .andExpect(jsonPath("$.techStatus").value("GOOD"));
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/timeline", id)
                                .param("eventType", "USE_STATUS")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].description").value("合成转备用"));
        authzJdbc.update("update asset.equipment set use_status='SEALED' where id=?", id);
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.availableActions[*].code")
                                .value(
                                        org.hamcrest.Matchers.not(
                                                org.hamcrest.Matchers.hasItem("set-use-status"))))
                .andExpect(
                        jsonPath("$.availableActions[*].code")
                                .value(org.hamcrest.Matchers.hasItem("set-tech-status")));
    }

    @Test
    void authorizedCurrentArchiveOffersTechnicalAssessment() throws Exception {
        var user = createDemoUsers();
        authorize(user, "WRITE", true);
        UUID id = equipment();
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(
                        jsonPath("$.availableActions[*].code")
                                .value(org.hamcrest.Matchers.hasItem("set-tech-status")));

        submit(
                        id,
                        session,
                        "tech",
                        "{\"version\":0,\"status\":\"DEFECTIVE\",\"reason\":\"合成评定依据\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.useStatus").value("RUNNING"))
                .andExpect(jsonPath("$.techStatus").value("DEFECTIVE"));
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.useStatus").value("RUNNING"))
                .andExpect(jsonPath("$.techStatus").value("DEFECTIVE"));
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/timeline", id)
                                .param("eventType", "TECH_STATUS")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].eventType").value("TECH_STATUS"))
                .andExpect(jsonPath("$.items[0].description").value("合成评定依据"));
    }

    @Test
    void techIsIndependentButSameTechCannotWrite() throws Exception {
        var user = createDemoUsers();
        authorize(user, "WRITE", true);
        UUID id = equipment();
        authzJdbc.update("update asset.equipment set use_status='SEALED' where id=?", id);
        var session = login(user.authorUsername(), user.authorPassword());
        long audits =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where doc_id=?", Long.class, id);
        submit(id, session, "tech", "{\"version\":0,\"status\":\"GOOD\",\"reason\":\"重复评定\"}")
                .andExpect(status().isConflict());
        unchanged(id, audits);
        submit(id, session, "tech", "{\"version\":0,\"status\":\"BAD\",\"reason\":\"独立评定\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.useStatus").value("SEALED"))
                .andExpect(jsonPath("$.availableActions[0].code").value("set-tech-status"));
    }

    @ParameterizedTest
    @CsvSource({"READ,true,404", "WRITE,false,403"})
    void scopeOrPermissionCannotBeReplaced(String access, boolean permission, int expected)
            throws Exception {
        var user = createDemoUsers();
        authorize(user, access, permission);
        UUID id = equipment();
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", id).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableActions").isEmpty());
        submit(id, session, "use", "{\"version\":0,\"status\":\"STANDBY\",\"reason\":\"调整\"}")
                .andExpect(status().is(expected));
        unchanged(id, 0);
    }

    @Test
    void invalidRequestsAndStaleVersionCannotWrite() throws Exception {
        var user = createDemoUsers();
        authorize(user, "WRITE", true);
        UUID id = equipment();
        var session = login(user.authorUsername(), user.authorPassword());
        submit(id, session, "use", "{\"version\":3,\"status\":\"STANDBY\",\"reason\":\"过期\"}")
                .andExpect(status().isConflict());
        for (String body :
                List.of(
                        "{\"status\":\"STANDBY\",\"reason\":\"缺版本\"}",
                        "{\"version\":0,\"status\":\"OTHER\",\"reason\":\"未知\"}",
                        "{\"version\":0,\"status\":\"STANDBY\",\"reason\":\" \"}"))
            submit(id, session, "use", body).andExpect(status().isBadRequest());
        unchanged(id, 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"EVENT", "EQUIPMENT"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void postAuditMutationRollsBack(String change) throws Exception {
        var user = createDemoUsers();
        authorize(user, "WRITE", true);
        UUID id = equipment();
        var session = login(user.authorUsername(), user.authorPassword());
        AuditApi target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(audit);
        doAnswer(
                        call -> {
                            Object result = call.callRealMethod();
                            if ("EVENT".equals(change))
                                authzJdbc.update(
                                        "update asset.equipment_event set title='错误摘要' where equipment_id=?",
                                        id);
                            else
                                authzJdbc.update(
                                        "update asset.equipment set remark='错误备注' where id=?", id);
                            return result;
                        })
                .when(target)
                .log(org.mockito.ArgumentMatchers.any());
        submit(id, session, "use", "{\"version\":0,\"status\":\"STANDBY\",\"reason\":\"回读拒绝\"}")
                .andExpect(status().isConflict());
        unchanged(id, 0);
        assertThat(
                        authzJdbc.queryForObject(
                                "select use_status from asset.equipment where id=?",
                                String.class,
                                id))
                .isEqualTo("RUNNING");
        assertThat(
                        authzJdbc.queryForObject(
                                "select remark from asset.equipment where id=?", String.class, id))
                .isNull();
    }
}

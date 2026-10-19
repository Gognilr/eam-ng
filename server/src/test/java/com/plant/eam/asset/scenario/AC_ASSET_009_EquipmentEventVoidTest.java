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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-009 履历作废HTTP与保留；摘要为SQL夹具，来源业务关闭联调另验")
class AC_ASSET_009_EquipmentEventVoidTest extends AuthzScenarioSupport {
    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    static final AtomicInteger sequence = new AtomicInteger();

    void authorize(DemoUsers user, String access, boolean record) {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view')",
                authorRoleId(user));
        if (record)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:record')",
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

    UUID event(UUID parent, String type) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment_event(id,equipment_id,event_type,occurred_at,title,attrs,source_doc_type,source_doc_no,operator_name) values(?,?,?,'2026-10-01T00:00:00Z'::timestamptz,'原始履历',cast(? as jsonb),'TEST_SOURCE','原来源编号','原录入者')",
                id,
                parent,
                type,
                "{\"historic\":12}");
        return id;
    }

    @ParameterizedTest
    @ValueSource(strings = {"CUSTOM", "REPAIR"})
    void voidsSummaryButRetainsOriginalEventAndEquipment(String type) throws Exception {
        var user = createDemoUsers();
        authorize(user, "WRITE", true);
        UUID parent = equipment(), id = event(parent, type);
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(
                        post(
                                        "/api/v1/asset/equipments/{id}/events/{event}/actions/void",
                                        parent,
                                        id)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"误录纠正\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.voided").value(true))
                .andExpect(jsonPath("$.voidReason").value("误录纠正"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.eventType").value(type))
                .andExpect(jsonPath("$.attrs.historic").value(12))
                .andExpect(jsonPath("$.sourceDocNo").value("原来源编号"))
                .andExpect(jsonPath("$.operatorName").value("原录入者"))
                .andExpect(jsonPath("$.availableActions").isEmpty());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}/timeline", parent).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(id.toString()))
                .andExpect(jsonPath("$.items[0].voided").value(true));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.equipment.event.void'",
                                Long.class,
                                parent))
                .isEqualTo(1L);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                parent))
                .isZero();
        mockMvc.perform(
                        post(
                                        "/api/v1/asset/equipments/{id}/events/{event}/actions/void",
                                        parent,
                                        id)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":1,\"reason\":\"重复作废\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-020"));
    }

    @Test
    void readGrantHidesVoidAndRejectsExecution() throws Exception {
        var user = createDemoUsers();
        authorize(user, "READ", true);
        UUID parent = equipment(), id = event(parent, "CUSTOM");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}/timeline", parent).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].availableActions").isEmpty());
        mockMvc.perform(
                        post(
                                        "/api/v1/asset/equipments/{id}/events/{event}/actions/void",
                                        parent,
                                        id)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"无写范围\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void wrongParentAndInvalidRequestCannotWrite() throws Exception {
        var user = createDemoUsers();
        authorize(user, "WRITE", true);
        UUID parent = equipment(), other = equipment(), id = event(parent, "CUSTOM");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}/timeline", parent).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].availableActions[0].code").value("void"));
        mockMvc.perform(
                        post("/api/v1/asset/equipments/{id}/events/{event}/actions/void", other, id)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"错父\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        post(
                                        "/api/v1/asset/equipments/{id}/events/{event}/actions/void",
                                        parent,
                                        id)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":4,\"reason\":\"过期版本\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(
                        post(
                                        "/api/v1/asset/equipments/{id}/events/{event}/actions/void",
                                        parent,
                                        id)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\" \"}"))
                .andExpect(status().isBadRequest());
        assertThat(
                        authzJdbc.queryForObject(
                                "select voided from asset.equipment_event where id=?",
                                Boolean.class,
                                id))
                .isFalse();
    }

    @Test
    void missingRecordPermissionRejectsAction() throws Exception {
        var user = createDemoUsers();
        authorize(user, "WRITE", false);
        UUID parent = equipment(), id = event(parent, "CUSTOM");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(
                        post(
                                        "/api/v1/asset/equipments/{id}/events/{event}/actions/void",
                                        parent,
                                        id)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"缺权限\"}"))
                .andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @ValueSource(strings = {"EVENT", "PARENT"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void auditCallbackCannotMutateOriginalEventOrEquipment(String change) throws Exception {
        var user = createDemoUsers();
        authorize(user, "WRITE", true);
        UUID parent = equipment(), id = event(parent, "CUSTOM");
        var session = login(user.authorUsername(), user.authorPassword());
        long before =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where doc_id=? and action='asset.equipment.event.void'",
                        Long.class,
                        parent);
        AuditApi target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(audit);
        doAnswer(
                        call -> {
                            Object result = call.callRealMethod();
                            if ("EVENT".equals(change))
                                authzJdbc.update(
                                        "update asset.equipment_event set title='错误回读' where id=?",
                                        id);
                            else
                                authzJdbc.update(
                                        "update asset.equipment set use_status='SEALED' where id=?",
                                        parent);
                            return result;
                        })
                .when(target)
                .log(org.mockito.ArgumentMatchers.any());
        mockMvc.perform(
                        post(
                                        "/api/v1/asset/equipments/{id}/events/{event}/actions/void",
                                        parent,
                                        id)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0,\"reason\":\"回滚校验\"}"))
                .andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select voided from asset.equipment_event where id=?",
                                Boolean.class,
                                id))
                .isFalse();
        assertThat(
                        authzJdbc.queryForObject(
                                "select title from asset.equipment_event where id=?",
                                String.class,
                                id))
                .isEqualTo("原始履历");
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment_event where id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select use_status from asset.equipment where id=?",
                                String.class,
                                parent))
                .isEqualTo("RUNNING");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.equipment.event.void'",
                                Long.class,
                                parent))
                .isEqualTo(before);
    }
}

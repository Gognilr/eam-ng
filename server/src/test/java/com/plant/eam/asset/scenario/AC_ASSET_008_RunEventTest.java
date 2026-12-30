package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.schedule.spi.RuntimeProvider;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

@DemoIntegrationTest
@DisplayName("AC-ASSET-008 设备启停、纠错、运行小时、周期来源及授权原子性")
class AC_ASSET_008_RunEventTest extends AuthzScenarioSupport {
    static final String EVENTS = "/api/v1/asset/run-events";
    static final AtomicInteger NUMBER = new AtomicInteger();
    @Autowired ObjectMapper json;
    @Autowired RuntimeProvider provider;

    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    UUID id, role;
    MockHttpSession session;
    OffsetDateTime ten;

    void prepare(String scope, boolean record) throws Exception {
        ten =
                LocalDate.now(clock)
                        .minusDays(2)
                        .atTime(10, 0)
                        .atZone(ZoneId.of("Asia/Shanghai"))
                        .toOffsetDateTime();
        var user = createDemoUsers();
        role = authorRoleId(user);
        id = UUID.randomUUID();
        var classification = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view')",
                role);
        if (record)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:run-event:record')",
                    role);
        authzJdbc.update(
                """
                insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version)
                values(?,?,?,ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-R']::varchar(32)[],'SPECIFIED',ARRAY['D-R']::varchar(32)[],0)
                """,
                UUID.randomUUID(),
                role,
                scope);
        authzJdbc.update(
                """
                insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code)
                values(?,?,1,?,'启停测试分类','D-R','S-R')
                """,
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                """
                insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status)
                values(?,?,'启停测试设备',?,'S-R','D-R','STANDBY')
                """,
                id,
                String.format(Locale.ROOT, "RT%08d", NUMBER.incrementAndGet()),
                classification);
        session = login(user.authorUsername(), user.authorPassword());
    }

    ResultActions send(String path, UUID key, Object body) throws Exception {
        return mockMvc.perform(
                post(path)
                        .session(session)
                        .with(csrf())
                        .header("Idempotency-Key", key.toString())
                        .contentType("application/json")
                        .content(json.writeValueAsString(body)));
    }

    Map<String, Object> input(String type, int version, OffsetDateTime at) {
        return new HashMap<>(
                Map.of(
                        "equipmentId",
                        id,
                        "eventType",
                        type,
                        "version",
                        version,
                        "occurredAt",
                        at.toString()));
    }

    ResultActions record(String type, int version, int hours) throws Exception {
        return send(EVENTS, UUID.randomUUID(), input(type, version, ten.plusHours(hours)));
    }

    UUID event(ResultActions result) throws Exception {
        return UUID.fromString(
                json.readTree(
                                result.andExpect(status().isCreated())
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsByteArray())
                        .get("id")
                        .asString());
    }

    int count() {
        return authzJdbc.queryForObject(
                "select count(*) from asset.run_event where equipment_id=?", Integer.class, id);
    }

    @Test
    void sixHoursVoidStopReplayAndConfirmWithExplicitTime() throws Exception {
        prepare("WRITE", true);
        var key = UUID.randomUUID();
        var start = input("START", 0, ten);
        UUID first = event(send(EVENTS, key, start));
        assertThat(event(send(EVENTS, key, start))).isEqualTo(first);
        send(EVENTS, key, input("STOP", 1, ten.plusHours(6))).andExpect(status().isConflict());
        UUID last = event(record("STOP", 1, 6));
        assertThat(count()).isEqualTo(2);
        assertThat(provider.cumulativeHours(id, ten.plusHours(9))).isEqualByComparingTo("6");
        assertThat(provider.cumulativeHours(id, ten.plusHours(2))).isEqualByComparingTo("2");
        assertThat(
                        authzJdbc.queryForObject(
                                """
                select run_micros from asset.runtime_daily where equipment_id=? and day=?
                """,
                                Long.class,
                                id,
                                ten.toLocalDate()))
                .isEqualTo(21_600_000_000L);
        mockMvc.perform(
                        get("/api/v1/asset/runtime")
                                .session(session)
                                .param("equipmentId", id.toString())
                                .param("from", ten.toString())
                                .param("to", ten.plusHours(7).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runHours").value(6.0))
                .andExpect(jsonPath("$.days[0].startCount").value(1))
                .andExpect(jsonPath("$.months[0].runMicros").value(21_600_000_000L));
        var body =
                Map.of("equipmentId", id, "version", 0, "equipmentVersion", 2, "reason", "停止时间录错");
        var voidKey = UUID.randomUUID();
        String path = EVENTS + "/" + last + "/actions/void";
        for (int retry = 0; retry < 2; retry++)
            send(path, voidKey, body)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.voided").value(true))
                    .andExpect(jsonPath("$.voidReason").value("停止时间录错"))
                    .andExpect(jsonPath("$.availableActions.length()").value(0));
        assertThat(provider.cumulativeHours(id, ten.plusHours(9))).isEqualByComparingTo("9");
        assertThat(
                        authzJdbc.queryForObject(
                                "select use_status from asset.equipment where id=?",
                                String.class,
                                id))
                .isEqualTo("RUNNING");
        var next = input("START", 3, ten.plusHours(8));
        send(EVENTS, UUID.randomUUID(), next)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSET-033"));
        next.put("confirmed", true);
        send(EVENTS, UUID.randomUUID(), next).andExpect(status().isConflict());
        next.put("inferredStopAt", ten.plusHours(8).toString());
        send(EVENTS, UUID.randomUUID(), next).andExpect(status().isConflict());
        assertThat(count()).isEqualTo(2);
        next.put("inferredStopAt", ten.plusHours(5).toString());
        var newId = event(send(EVENTS, UUID.randomUUID(), next));
        assertThat(count()).isEqualTo(4);
        assertThat(
                        authzJdbc.queryForObject(
                                """
                select source_doc_id from asset.run_event where equipment_id=? and source='INFERRED'
                """,
                                UUID.class,
                                id))
                .isEqualTo(newId);
        assertThat(provider.cumulativeHours(id, ten.plusHours(10))).isEqualByComparingTo("7");
        mockMvc.perform(
                        get(EVENTS)
                                .session(session)
                                .param("equipmentId", id.toString())
                                .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.items[0].id").value(newId.toString()))
                .andExpect(jsonPath("$.items[1].source").value("INFERRED"));
        mockMvc.perform(
                        get(EVENTS)
                                .session(session)
                                .param("equipmentId", id.toString())
                                .param("page", "2")
                                .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(first.toString()))
                .andExpect(jsonPath("$.items[1].id").value(last.toString()))
                .andExpect(jsonPath("$.items[1].voided").value(true))
                .andExpect(jsonPath("$.items[1].voidReason").value("停止时间录错"))
                .andExpect(jsonPath("$.items[1].availableActions.length()").value(0));
        assertThat(
                        authzJdbc.queryForObject(
                                """
                select count(*) from asset.equipment_event where equipment_id=? and event_type='USE_STATUS'
                """,
                                Integer.class,
                                id))
                .isEqualTo(3);
        assertThat(
                        authzJdbc.queryForObject(
                                """
                select count(*) from sys.aud_log where doc_id=? and action='asset.run-event.void'
                """,
                                Integer.class,
                                id))
                .isOne();
    }

    @Test
    void malformedInputAndOutOfOrderCannotInventTime() throws Exception {
        prepare("WRITE", true);
        authzJdbc.update("update asset.equipment set use_status='RUNNING' where id=?", id);
        record("STOP", 0, 1).andExpect(status().isConflict());
        var spoof = input("START", 0, ten);
        spoof.put("source", "SWITCH_TASK");
        send(EVENTS, UUID.randomUUID(), spoof).andExpect(status().isBadRequest());
        record("START", 0, 0).andExpect(status().isCreated());
        record("STOP", 0, 2).andExpect(status().isConflict());
        record("STOP", 1, 0).andExpect(status().isConflict());
        record("STOP", 1, -1).andExpect(status().isConflict());
        record("STOP", 1, 1).andExpect(status().isCreated());
        record("STOP", 2, 2).andExpect(status().isConflict());
        assertThat(count()).isEqualTo(2);
        assertThat(provider.cumulativeHours(id, ten.plusHours(5))).isEqualByComparingTo("1");
    }

    @Test
    void voidCreatesExplicitGapAndOnlyCorrectionClearsIt() throws Exception {
        prepare("WRITE", true);
        event(record("START", 0, 0));
        var wrong = event(record("STOP", 1, 2));
        event(record("START", 2, 4));
        send(
                        EVENTS + "/" + wrong + "/actions/void",
                        UUID.randomUUID(),
                        Map.of(
                                "equipmentId",
                                id,
                                "version",
                                0,
                                "equipmentVersion",
                                3,
                                "reason",
                                "需重填"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.needsReview").value(true));
        assertThat(provider.cumulativeHours(id, ten.plusHours(6))).isNull();
        event(record("STOP", 4, 3));
        assertThat(provider.cumulativeHours(id, ten.plusHours(6))).isEqualByComparingTo("5");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"UNDER_REPAIR", "IDLE", "SEALED", "PENDING_SCRAP", "SCRAPPED", "OUTSOURCED"})
    void protectsBusinessStates(String state) throws Exception {
        prepare("WRITE", true);
        authzJdbc.update("update asset.equipment set use_status=? where id=?", state, id);
        record("START", 0, 0).andExpect(status().isConflict());
        assertThat(count()).isZero();
    }

    @Test
    void readOnlyCannotWriteAndOtherDomainCannotSee() throws Exception {
        prepare("READ", true);
        record("START", 0, 0).andExpect(status().isNotFound());
        authzJdbc.update("update asset.equipment set domain_code='HIDDEN' where id=?", id);
        mockMvc.perform(get(EVENTS).session(session).param("equipmentId", id.toString()))
                .andExpect(status().isNotFound());
        assertThat(count()).isZero();
    }

    @Test
    void viewAndWriteScopeDoNotGrantRecordPermission() throws Exception {
        prepare("WRITE", false);
        record("START", 0, 0).andExpect(status().isForbidden());
        assertThat(count()).isZero();
    }

    @Test
    void auditFailureRollsBackAllChanges() throws Exception {
        prepare("WRITE", true);
        doReturn(null).when(audit).log(any());
        record("START", 0, 0).andExpect(status().isInternalServerError());
        assertThat(count()).isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.runtime_daily where equipment_id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where equipment_id=?",
                                Integer.class,
                                id))
                .isZero();
    }
}

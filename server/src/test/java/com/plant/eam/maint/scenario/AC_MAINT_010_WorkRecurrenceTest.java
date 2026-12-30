package com.plant.eam.maint.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.maint.api.WorkOrderClosed;
import com.plant.eam.maint.spi.WorkEvidence;
import com.plant.eam.maint.spi.WorkEvidence.Proof;
import com.plant.eam.maint.support.MaintFixture;
import com.plant.eam.support.DemoIntegrationTest;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@DemoIntegrationTest
@RecordApplicationEvents
@DisplayName("AC-MAINT-010 同一实物的故障复发与完工原件")
class AC_MAINT_010_WorkRecurrenceTest extends MaintFixture {
    @MockitoBean WorkEvidence evidence;
    @Autowired ApplicationEvents events;

    @BeforeEach
    void setup() throws Exception {
        setupActor();
        configure();
        when(evidence.verified(any()))
                .thenReturn(
                        Optional.of(
                                new Proof(
                                        UUID.randomUUID(),
                                        UUID.randomUUID(),
                                        UUID.randomUUID(),
                                        new BigDecimal("12.35"),
                                        15L,
                                        List.of(),
                                        List.of(4, 4, 4, 4))));
    }

    UUID finish(String part) throws Exception {
        var id = pending();
        ok(id, "take", 4, Map.of());
        ok(id, "start", 5, Map.of());
        ok(
                id,
                "complete",
                6,
                Map.of(
                        "record",
                        Map.of(
                                "part",
                                part,
                                "mode",
                                "异响",
                                "cause",
                                "磨损",
                                "measure",
                                "更换密封",
                                "repairResult",
                                "FULL",
                                "techStatus",
                                "GOOD")));
        return id;
    }

    void close(UUID id) throws Exception {
        var worker = session;
        session = local();
        ok(id, "feedback", 7, Map.of("reason", "检查原件"));
        session = local();
        ok(id, "accept", 8, Map.of("reason", "验收合格"));
        ok(id, "accept", 8, Map.of("reason", "验收合格"));
        session = worker;
    }

    @Test
    @DisplayName("AC-MAINT-010 首次维修完工和关闭各存实际时间，未计故障不标记返修")
    void firstRepair() throws Exception {
        var id = finish("泵体");
        close(id);
        var row =
                authzJdbc.queryForMap(
                        """
             select to_jsonb(w)->>'completed_at' as finished, to_jsonb(w)->>'closed_at' as closed,
             to_jsonb(w)->>'rework' as repeat from maint.work_order w where id=? and status='CLOSED'
             """,
                        id);
        assertThat(row.get("finished")).as("完工实际时刻").isNotNull();
        assertThat(row.get("closed")).isNotNull();
        assertThat(row.get("repeat")).isEqualTo("false");
    }

    @Test
    @DisplayName("AC-SRCH-001 候选不能以查看权直读，审核发布后原单失权立即不可见")
    void publishedCase() throws Exception {
        authzJdbc.update("update maint.wo_type set failure_counted=true where code='FAULT'");
        try {
            var order = finish("密封");
            close(order);
            var id =
                    authzJdbc.queryForObject(
                            "select id from maint.fault_case where source_wo_id=?",
                            UUID.class,
                            order);
            var path = "/api/v1/maint/fault-cases/" + id;
            grantUserPermission(users.authorUserId(), "maint:case:view");
            session = login(users.authorUsername(), users.authorPassword());
            mockMvc.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                            path)
                                    .session(session))
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .status()
                                    .isNotFound());
            grantUserPermission(users.authorUserId(), "maint:case:review");
            session = login(users.authorUsername(), users.authorPassword());
            var approve = Map.of("version", 0, "title", "机械密封", "tags", List.of("泵"));
            var receipt =
                    read(
                            mockMvc.perform(
                                            org.springframework.test.web.servlet.request
                                                    .MockMvcRequestBuilders.post(
                                                            path + "/actions/approve")
                                                    .session(session)
                                                    .with(
                                                            org.springframework.security.test.web
                                                                    .servlet.request
                                                                    .SecurityMockMvcRequestPostProcessors
                                                                    .csrf())
                                                    .contentType("application/json")
                                                    .content(
                                                            objectMapper.writeValueAsString(
                                                                    approve)))
                                    .andExpect(
                                            org.springframework.test.web.servlet.result
                                                    .MockMvcResultMatchers.status()
                                                    .isOk()));
            assertThat(receipt.path("status").asText()).isEqualTo("APPROVED");
            // 审核动作返回摘要，原件及原因由有权详情回读。
            var result =
                    read(
                            mockMvc.perform(
                                            org.springframework.test.web.servlet.request
                                                    .MockMvcRequestBuilders.get(path)
                                                    .session(session))
                                    .andExpect(
                                            org.springframework.test.web.servlet.result
                                                    .MockMvcResultMatchers.status()
                                                    .isOk()));
            assertThat(result.path("row")).isEqualTo(receipt);
            assertThat(result.path("cause").asText()).isEqualTo("磨损");
            assertThat(
                            authzJdbc.queryForObject(
                                    "select count(*) from sys.srch_doc where doc_type='WO' and doc_id=? and enabled",
                                    Long.class,
                                    order))
                    .isOne();
            mockMvc.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                    .post(path + "/actions/approve")
                                    .session(session)
                                    .with(
                                            org.springframework.security.test.web.servlet.request
                                                    .SecurityMockMvcRequestPostProcessors.csrf())
                                    .contentType("application/json")
                                    .content(objectMapper.writeValueAsString(approve)))
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .status()
                                    .isConflict());
            authzJdbc.update(
                    "delete from sys.auth_scope_rule where role_id=? and 'WO'=any(doc_types)",
                    role);
            authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
            mockMvc.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                            path)
                                    .session(session))
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .status()
                                    .isNotFound());
        } finally {
            authzJdbc.update("update maint.wo_type set failure_counted=false where code='FAULT'");
        }
    }

    private UUID previous(UUID id) {
        return authzJdbc.queryForObject(
                "select rework_of_wo_id from maint.work_order where id=?", UUID.class, id);
    }

    @Test
    @DisplayName("AC-MAINT-010 复发窗口含下限，超期、异部位、晚于故障的关闭和未关闭记录不串单")
    void recurrence() throws Exception {
        authzJdbc.update("update maint.wo_type set failure_counted=true where code='FAULT'");
        try {
            var prior = finish("泵体");
            assertThat(previous(finish("泵体"))).isNull();
            close(prior);
            // 原故障是历史迟报样本，今天才关闭的工单不能倒推为来源。
            assertThat(previous(finish("泵体"))).isNull();
            authzJdbc.update(
                    "update maint.work_order set closed_at=occurred_at-interval '30 days 1 second' where id=?",
                    prior);
            assertThat(previous(finish("泵体"))).isNull();
            authzJdbc.update(
                    "update maint.work_order set closed_at=occurred_at-interval '30 days' where id=?",
                    prior);
            assertThat(previous(finish("电机"))).isNull();
            var current = finish(" 泵体 ");
            assertThat(previous(current)).isEqualTo(prior);
            assertThat(
                            authzJdbc.queryForObject(
                                    "select rework from maint.work_order where id=?",
                                    Boolean.class,
                                    current))
                    .isTrue();
            publish("MAINT_REWORK", Map.of("reworkDays", 31, "samePartRequired", false));
            assertThat(previous(finish("电机"))).isEqualTo(prior);
        } finally {
            authzJdbc.update("update maint.wo_type set failure_counted=false where code='FAULT'");
        }
        assertThat(previous(finish("泵体"))).isNull();
    }

    @Test
    @DisplayName("AC-MAINT-014 关单时按接单和最终完工分别判定时限，按创建时配置只存一份未审核案例")
    void closedOutcome() throws Exception {
        authzJdbc.update("update maint.wo_type set failure_counted=true where code='FAULT'");
        UUID id;
        try {
            id = finish("泵体");
        } finally {
            authzJdbc.update("update maint.wo_type set failure_counted=false where code='FAULT'");
        }
        authzJdbc.update(
                "update maint.work_order set response_due_at=taken_at, finish_due_at=completed_at-interval '1 second' where id=?",
                id);
        close(id);
        var row =
                authzJdbc.queryForMap(
                        """
             select to_jsonb(w)->>'response_on_time' as response, to_jsonb(w)->>'finish_on_time' as finish
             from maint.work_order w where id=? and status='CLOSED'
             """,
                        id);
        assertThat(row.get("response")).as("恰好在响应截止时间接单").isEqualTo("true");
        assertThat(row.get("finish")).isEqualTo("false");
        assertThat(
                        events.stream(WorkOrderClosed.class)
                                .filter(event -> id.equals(event.workOrderId())))
                .singleElement()
                .satisfies(event -> assertThat(event.equipmentId()).isEqualTo(old));
        assertThat(
                        authzJdbc.queryForObject(
                                """
            select count(*) from maint.fault_case c join maint.wo_execution x on x.id=c.completion_id
            where c.source_wo_id=? and c.equipment_id=? and x.wo_id=c.source_wo_id and x.action='complete'
            and c.phenomenon='异响' and c.cause='磨损' and c.measure='更换密封'
            and c.photo_ids[1]::text=x.proof->>'photo' and c.status='CANDIDATE' and not c.typical
            """,
                                Long.class,
                                id,
                                old))
                .isOne();
    }

    @Test
    @DisplayName("AC-MAINT-014 不计故障和未指定完成时限时不追认故障案例或及时")
    void noDeadline() throws Exception {
        var id = finish("泵体");
        assertThat(events.stream(WorkOrderClosed.class)).isEmpty();
        authzJdbc.update(
                "update maint.work_order set response_due_at=taken_at-interval '1 second',finish_due_at=null where id=?",
                id);
        authzJdbc.update("update maint.wo_type set failure_counted=true where code='FAULT'");
        try {
            close(id);
        } finally {
            authzJdbc.update("update maint.wo_type set failure_counted=false where code='FAULT'");
        }
        assertThat(
                        authzJdbc.queryForObject(
                                "select not response_on_time and finish_on_time is null from maint.work_order where id=?",
                                Boolean.class,
                                id))
                .isTrue();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.fault_case where source_wo_id=?",
                                Long.class,
                                id))
                .isZero();
    }
}

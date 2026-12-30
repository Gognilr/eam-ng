package com.plant.eam.maint.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.maint.spi.WorkEvidence;
import com.plant.eam.maint.spi.WorkEvidence.*;
import com.plant.eam.maint.support.MaintFixture;
import com.plant.eam.support.DemoIntegrationTest;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@DemoIntegrationTest
@DisplayName("AC-MAINT-014 真实工单和履历事务，许可与验收凭据为隔离夹具")
class AC_MAINT_014_WorkClosureTest extends MaintFixture {
    @MockitoBean WorkEvidence evidence;
    UUID id;

    @BeforeEach
    void prepare() throws Exception {
        setupActor();
        configure();
        id = pending();
        ok(id, "take", 4, Map.of());
    }

    @Test
    @DisplayName("AC-MAINT-005 许可依据缺失时不得开工")
    void missing() throws Exception {
        act(id, "start", 5, Map.of()).andExpect(status().isConflict());
        assertThat(getOrder(id).path("blockedReason").asText()).contains("许可");
        assertThat(getOrder(id).path("status").asText()).isEqualTo("PREPARING");
    }

    @Test
    @DisplayName("AC-MAINT-014 已核开工凭据，原始过程记录随单读回")
    void start() throws Exception {
        var basis = new Proof(UUID.randomUUID(), null, null, null, null, null, null);
        when(evidence.verified(any())).thenReturn(Optional.of(basis));
        assertThat(ok(id, "start", 5, Map.of()).path("status").asText()).isEqualTo("IN_PROGRESS");
        ok(id, "log", 6, Map.of("reason", "核查密封"));
        assertThat(getOrder(id).path("history").toString()).contains("核查密封");
    }

    Map<String, Object> completion() {
        return Map.of(
                "record",
                Map.of(
                        "part",
                        "泵体",
                        "mode",
                        "异响",
                        "cause",
                        "磨损",
                        "measure",
                        "更换密封",
                        "repairResult",
                        "FULL",
                        "techStatus",
                        "GOOD"));
    }

    UUID store = UUID.randomUUID(), item = UUID.randomUUID(), line = UUID.randomUUID();
    Material change = new Material(UUID.randomUUID(), line, store, item, new BigDecimal("3"), null);

    void verified(List<Material> lines) {
        var basis =
                new Proof(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        new BigDecimal("21.50"),
                        30L,
                        lines,
                        List.of(4, 4, 4, 4));
        when(evidence.verified(any())).thenReturn(Optional.of(basis));
    }

    void stock() throws Exception {
        grantUserPermission(users.authorUserId(), "spare:side:view");
        grantUserPermission(users.authorUserId(), "spare:side:manage");
        session = login(users.authorUsername(), users.authorPassword());
        authzJdbc.update(
                "insert into spare.side_store(id,code,name,location_id,owner_org_id,enabled)values(?,?,'虚构机旁',?,?,true)",
                store,
                store.toString().substring(0, 15),
                tag,
                unit);
        authzJdbc.update(
                "insert into spare.side_item(id,store_id,item_name,unit,qty) values(?,?,'密封','件',5)",
                item,
                store);
    }

    BigDecimal balance() {
        return authzJdbc.queryForObject(
                "select qty from spare.side_item where id=?", BigDecimal.class, item);
    }

    @Test
    @DisplayName("AC-SPARE-005 缺完工照片、库存不足或依据失效时同一事务不留执行记录和出库")
    void insufficient() throws Exception {
        stock();
        verified(List.of(change));
        ok(id, "start", 5, Map.of());
        when(evidence.verified(any())).thenReturn(Optional.empty());
        act(id, "complete", 6, completion()).andExpect(status().isConflict());
        verified(
                List.of(
                        change,
                        new Material(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                store,
                                item,
                                new BigDecimal("4"),
                                null)));
        act(id, "complete", 6, completion()).andExpect(status().isConflict());
        assertThat(balance()).isEqualByComparingTo("5");
        assertThat(getOrder(id).path("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from spare.side_txn where wo_id=?",
                                Long.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_execution where wo_id=? and action='complete'",
                                Long.class,
                                id))
                .isZero();
    }

    @Test
    @DisplayName("AC-MAINT-014 换下原泵返工不重复扣料，退料核上限，独立反馈验收，关单重放唯一履历")
    void close() throws Exception {
        stock();
        var worker = session;
        var feedback = local();
        var acceptance = local();
        var spare = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,owner_org_id,location_id,tag_no) select ?,?,'替换泵',class_id,specialty_code,domain_code,'RUNNING',owner_org_id,?,(select tag_no from asset.location where id=?) from asset.equipment where id=?",
                spare,
                "EQ" + codes.incrementAndGet(),
                tag,
                tag,
                old);
        authzJdbc.update(
                "insert into asset.install_hist(equipment_id,location_id,installed_at) values(?,?,'2020-01-02T00:00+08')",
                spare,
                tag);
        verified(List.of(change));
        ok(id, "start", 5, Map.of());
        ok(id, "log", 6, Map.of("reason", "密封损坏"));
        assertThat(ok(id, "complete", 7, completion()).path("status").asText())
                .isEqualTo("PENDING_ACCEPTANCE");
        assertThat(balance()).isEqualByComparingTo("2");
        act(id, "accept", 8, Map.of("reason", "自行通过")).andExpect(status().isConflict());
        session = feedback;
        assertThat(getOrder(id).path("history").toString()).contains("更换密封");
        ok(id, "feedback", 8, Map.of("reason", "核对原始记录"));
        session = acceptance;
        ok(id, "accept-fail", 9, Map.of("reason", "仍有异响"));
        session = worker;
        var original =
                authzJdbc.queryForObject(
                        "select id from spare.side_txn where wo_id=?", UUID.class, id);
        var undo =
                new Material(UUID.randomUUID(), line, store, item, new BigDecimal("4"), original);
        verified(List.of(change, undo));
        act(id, "complete", 10, completion()).andExpect(status().isConflict());
        assertThat(balance()).isEqualByComparingTo("2");
        verified(
                List.of(
                        change,
                        new Material(
                                UUID.randomUUID(), line, store, item, BigDecimal.ONE, original)));
        ok(id, "complete", 10, completion());
        assertThat(balance()).isEqualByComparingTo("3");
        session = acceptance;
        act(id, "accept", 11, Map.of("reason", "不能复用旧反馈")).andExpect(status().isConflict());
        session = feedback;
        ok(id, "feedback", 11, Map.of("reason", "复核新记录"));
        session = acceptance;
        var confirmation = Map.<String, Object>of("reason", "复验通过");
        assertThat(ok(id, "accept", 12, confirmation).path("status").asText()).isEqualTo("CLOSED");
        ok(id, "accept", 12, confirmation);
        act(id, "accept", 12, Map.of("reason", "异载荷")).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where equipment_id=? and event_type='REPAIR'",
                                Long.class,
                                old))
                .isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment where id=? and location_id is null and tech_status='GOOD' and use_status='UNDER_REPAIR'",
                                Long.class,
                                old))
                .isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment where id=? and location_id=? and use_status='RUNNING' and version=0",
                                Long.class,
                                spare,
                                tag))
                .isOne();
        var response =
                read(
                        mockMvc.perform(
                                        org.springframework.test.web.servlet.request
                                                .MockMvcRequestBuilders.get(
                                                        "/api/v1/asset/equipments/"
                                                                + old
                                                                + "/timeline")
                                                .param("eventType", "REPAIR")
                                                .param("page", "1")
                                                .param("size", "20")
                                                .session(session))
                                .andExpect(status().isOk()));
        assertThat(response.path("total").asInt()).isEqualTo(1);
        assertThat(response.path("items").get(0).path("equipmentId").asText())
                .isEqualTo(old.toString());
    }

    @Test
    @DisplayName("AC-MAINT-009 二级验收不允许降为单级，未写技术状况或机旁流水")
    void noDowngrade() throws Exception {
        stock();
        publish(
                "MAINT_ACCEPT",
                Map.of("levels", List.of(Map.of("name", "一级验收"), Map.of("name", "二级验收"))));
        var second = pending();
        ok(second, "take", 4, Map.of());
        verified(List.of(change));
        ok(second, "start", 5, Map.of());
        act(second, "complete", 6, completion()).andExpect(status().isConflict());
        assertThat(balance()).isEqualByComparingTo("5");
        assertThat(getOrder(second).path("status").asText()).isEqualTo("IN_PROGRESS");
    }

    @Test
    @DisplayName("AC-MAINT-016 未经完工提供方核实的照片或检查结果不得被请求伪造")
    void noPhoto() throws Exception {
        verified(List.of());
        ok(id, "start", 5, Map.of());
        when(evidence.verified(any()))
                .thenReturn(
                        Optional.of(
                                new Proof(
                                        UUID.randomUUID(),
                                        null,
                                        null,
                                        BigDecimal.ZERO,
                                        0L,
                                        List.of(),
                                        null)));
        act(id, "complete", 6, completion()).andExpect(status().isConflict());
        assertThat(getOrder(id).path("status").asText()).isEqualTo("IN_PROGRESS");
    }

    @Test
    @DisplayName("AC-MAINT-014 四项验收分值均须在业务范围内，非法评价不能关单入履历")
    void invalidRatings() throws Exception {
        var feedback = local();
        var acceptance = local();
        verified(List.of());
        ok(id, "start", 5, Map.of());
        ok(id, "complete", 6, completion());
        session = feedback;
        ok(id, "feedback", 7, Map.of("reason", "核实记录"));
        session = acceptance;
        for (int score : List.of(0, 6)) {
            when(evidence.verified(any()))
                    .thenReturn(
                            Optional.of(
                                    new Proof(
                                            UUID.randomUUID(),
                                            null,
                                            UUID.randomUUID(),
                                            null,
                                            null,
                                            null,
                                            List.of(4, score, 4, 4))));
            act(id, "accept", 8, Map.of("reason", "验收")).andExpect(status().isConflict());
            assertThat(getOrder(id).path("status").asText()).isEqualTo("PENDING_ACCEPTANCE");
            assertThat(
                            authzJdbc.queryForObject(
                                    "select count(*) from maint.wo_execution where wo_id=? and action='accept'",
                                    Long.class,
                                    id))
                    .isZero();
        }
    }

    @Test
    @DisplayName("AC-MAINT-007 暂停锁定提交规则，恢复另核依据，只顺延完成时限一次")
    void suspension() throws Exception {
        verified(List.of());
        publish(
                "MAINT_SLA",
                Map.of("responseMin", 60, "completeHours", 24, "pauseStopsClock", true));
        UUID order = pending();
        ok(order, "take", 4, Map.of());
        ok(order, "start", 5, Map.of());
        var before =
                authzJdbc.queryForMap(
                        "select response_due_at,finish_due_at from maint.work_order where id=?",
                        order);
        publish(
                "MAINT_SLA",
                Map.of("responseMin", 60, "completeHours", 24, "pauseStopsClock", false));
        assertThat(ok(order, "suspend", 6, Map.of("reason", "SPARE")).path("status").asText())
                .isEqualTo("SUSPENDED");
        when(evidence.verified(any())).thenReturn(Optional.empty());
        assertThat(getOrder(order).path("availableActions").toString())
                .doesNotContain("resume", "complete", "log");
        act(order, "resume", 7, Map.of()).andExpect(status().isConflict());
        act(order, "complete", 7, completion()).andExpect(status().isConflict());
        verified(List.of());
        assertThat(ok(order, "resume", 7, Map.of()).path("status").asText())
                .isEqualTo("IN_PROGRESS");
        act(order, "resume", 7, Map.of()).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                """
             select count(*) from maint.work_order w join maint.wo_suspension s on s.wo_id=w.id
             join maint.wo_execution x on x.wo_id=w.id and x.version=s.ended_version
             where w.id=? and s.reason_code='SPARE' and s.reason_text='等备件' and s.stops_clock
             and s.ended_at>s.started_at and s.started_version=7 and s.ended_version=8
             and w.response_due_at=? and w.finish_due_at=?::timestamptz+(s.ended_at-s.started_at)
             and x.action='resume' and x.proof is not null
             """,
                                Integer.class,
                                order,
                                before.get("response_due_at"),
                                before.get("finish_due_at")))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-MAINT-007 计时不停与无完成时限，拒绝空原因、非法代码和重复暂停")
    void runningClock() throws Exception {
        verified(List.of());
        ok(id, "start", 5, Map.of());
        var due =
                authzJdbc.queryForMap("select finish_due_at from maint.work_order where id=?", id);
        act(id, "suspend", 6, Map.of()).andExpect(status().isBadRequest());
        act(id, "suspend", 6, Map.of("reason", "A".repeat(33))).andExpect(status().isBadRequest());
        act(id, "suspend", 6, Map.of("reason", "UNKNOWN")).andExpect(status().is(422));
        ok(id, "suspend", 6, Map.of("reason", "OTHER"));
        act(id, "suspend", 7, Map.of("reason", "OTHER")).andExpect(status().isConflict());
        ok(id, "resume", 7, Map.of());
        assertThat(
                        authzJdbc.queryForMap(
                                "select finish_due_at from maint.work_order where id=?", id))
                .isEqualTo(due);
        publish("MAINT_SLA", Map.of("responseMin", 60, "pauseStopsClock", true));
        UUID other = pending();
        ok(other, "take", 4, Map.of());
        ok(other, "start", 5, Map.of());
        ok(other, "suspend", 6, Map.of("reason", "SHUTDOWN_WINDOW"));
        ok(other, "resume", 7, Map.of());
        assertThat(
                        authzJdbc
                                .queryForMap(
                                        "select finish_due_at from maint.work_order where id=?",
                                        other)
                                .get("finish_due_at"))
                .isNull();
    }

    private Map<String, Object> temporary(UUID fact) {
        var data = new HashMap<String, Object>();
        data.put(
                "record",
                Map.of(
                        "part",
                        "泵体",
                        "mode",
                        "异响",
                        "cause",
                        "磨损",
                        "measure",
                        "应急密封",
                        "repairResult",
                        "TEMPORARY",
                        "techStatus",
                        "DEFECTIVE"));
        data.put("newFact", fact == null);
        if (fact != null) data.put("factId", fact);
        return data;
    }

    @Test
    @DisplayName("AC-MAINT-008 临时处理必须有独立入口，缺跟踪类型不得提交")
    void temporaryGuard() throws Exception {
        verified(List.of());
        ok(id, "start", 5, Map.of());
        act(id, "complete-temporary", 6, temporary(null)).andExpect(status().isConflict());
        act(id, "complete", 6, Map.of("record", temporary(null).get("record")))
                .andExpect(status().isBadRequest());
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(6);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_execution where wo_id=? and action='complete'",
                                Integer.class,
                                id))
                .isZero();
    }

    private tools.jackson.databind.JsonNode links(UUID order) throws Exception {
        return read(
                mockMvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .get(BASE + "/" + order + "/follow-ups")
                                        .session(session))
                        .andExpect(status().isOk()));
    }

    @Test
    @DisplayName("AC-MAINT-008 原实物临时处理产生草稿，复用前轮事实不重建，另一事实独立成单")
    void followUp() throws Exception {
        verified(List.of());
        var worker = session;
        var response = local();
        var reviewer = local();
        ok(id, "start", 5, Map.of());
        assertThat(links(id).size()).isZero();
        authzJdbc.update(
                "insert into maint.wo_type(code,default_priority,number_rule_code,enabled,failure_counted) values('FICT_REVIEW','NORMAL','WO',true,false)");
        authzJdbc.update(
                "update maint.wo_type set follow_up_type_code='FICT_REVIEW' where code='FAULT'");
        assertThat(getOrder(id).path("availableActions").toString()).contains("complete-temporary");
        ok(id, "complete-temporary", 6, temporary(null));
        act(id, "complete-temporary", 6, temporary(null)).andExpect(status().isConflict());
        var link = links(id).get(0);
        UUID other = UUID.fromString(link.path("orderId").asText());
        UUID fact = UUID.fromString(link.path("factId").asText());
        assertThat(links(other).get(0).path("orderId").asText()).isEqualTo(id.toString());
        assertThat(
                        authzJdbc.queryForObject(
                                """
          select count(*) from maint.work_order c join maint.work_order w on c.follow_up_of_wo_id=w.id
          where c.id=? and c.source_type='FOLLOW_UP' and c.status='DRAFT' and c.wo_type_code='FICT_REVIEW'
          and not c.failure_counted and c.equipment_id=w.equipment_id and c.installation_id=w.installation_id
          and c.occurred_at=w.occurred_at and c.temporary_fact_id=? and c.exec_org_id is null and c.doc_no<>w.doc_no
          """,
                                Integer.class,
                                other,
                                fact))
                .isEqualTo(1);
        for (int v : List.of(7, 10)) {
            session = response;
            ok(id, "feedback", v, Map.of("reason", "核对"));
            session = reviewer;
            ok(id, "accept-fail", v + 1, Map.of("reason", "继续处理"));
            session = worker;
            if (v == 7) {
                act(id, "complete-temporary", v + 2, temporary(UUID.randomUUID()))
                        .andExpect(status().isConflict());
                assertThat(getOrder(id).path("version").asInt()).isEqualTo(v + 2);
                ok(id, "complete-temporary", v + 2, temporary(fact));
                assertThat(links(id).size()).isOne();
            } else ok(id, "complete-temporary", v + 2, temporary(null));
        }
        assertThat(links(id).size()).isEqualTo(2);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_temporary_use where follow_up_id=?",
                                Integer.class,
                                other))
                .isEqualTo(2);
        facts(other, 0);
        assertThat(ok(other, "submit", 2, Map.of()).path("status").asText())
                .isEqualTo("PENDING_DISPATCH");
    }

    @Test
    @DisplayName("AC-MAINT-008 引用其他工单原件整单回滚，双重选择或未选择不得提交")
    void temporaryMismatch() throws Exception {
        verified(List.of());
        authzJdbc.update(
                "insert into maint.wo_type(code,default_priority,number_rule_code,enabled,failure_counted) values('FICT_TRACE','NORMAL','WO',true,false)");
        authzJdbc.update(
                "update maint.wo_type set follow_up_type_code='FICT_TRACE' where code='FAULT'");
        ok(id, "start", 5, Map.of());
        ok(id, "complete-temporary", 6, temporary(null));
        var fact = UUID.fromString(links(id).get(0).path("factId").asText());
        var order = pending();
        ok(order, "take", 4, Map.of());
        ok(order, "start", 5, Map.of());
        var both = temporary(fact);
        both.put("newFact", true);
        act(order, "complete-temporary", 6, both).andExpect(status().isBadRequest());
        var missing = temporary(null);
        missing.put("newFact", false);
        act(order, "complete-temporary", 6, missing).andExpect(status().isBadRequest());
        act(order, "complete-temporary", 6, temporary(fact)).andExpect(status().isConflict());
        assertThat(links(order).size()).isZero();
        assertThat(getOrder(order).path("version").asInt()).isEqualTo(6);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_execution where wo_id=? and action='complete'",
                                Integer.class,
                                order))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_temporary_use where fact_id=?",
                                Integer.class,
                                fact))
                .isOne();
    }

    @Test
    @DisplayName("AC-MAINT-007 历史最新提交无计时快照时不向前借用也不写半条暂停")
    void legacySubmission() throws Exception {
        verified(List.of());
        ok(id, "start", 5, Map.of());
        authzJdbc.update(
                "update maint.wo_action set pause_stops_clock=null where wo_id=? and action='submit'",
                id);
        act(id, "suspend", 6, Map.of("reason", "SPARE")).andExpect(status().isConflict());
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(6);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_suspension where wo_id=?",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    @DisplayName("AC-MAINT-005 运行中不预告开工，预览后状态变化不可恢复")
    void equipmentReadiness() throws Exception {
        verified(List.of());
        authzJdbc.update("update asset.equipment set use_status='RUNNING' where id=?", old);
        var running = getOrder(id);
        assertThat(running.path("availableActions").toString()).doesNotContain("start");
        assertThat(running.path("blockedReason").asText()).contains("停机");
        act(id, "start", 5, Map.of()).andExpect(status().isConflict());
        authzJdbc.update("update asset.equipment set use_status='STANDBY' where id=?", old);
        ok(id, "start", 5, Map.of());
        ok(id, "suspend", 6, Map.of("reason", "SPARE"));
        assertThat(getOrder(id).path("availableActions").toString()).contains("resume");
        authzJdbc.update("update asset.equipment set use_status='STANDBY' where id=?", old);
        act(id, "resume", 7, Map.of()).andExpect(status().isConflict());
        var suspended = getOrder(id);
        assertThat(suspended.path("availableActions").toString()).doesNotContain("resume");
        assertThat(suspended.path("blockedReason").asText()).contains("检修");
        assertThat(suspended.path("version").asInt()).isEqualTo(7);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_execution where wo_id=? and action='resume'",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    @DisplayName("AC-MAINT-009 缺少对应动作的游离反馈不能触发验收")
    void unrelatedFeedback() throws Exception {
        verified(List.of());
        var reviewer = local();
        ok(id, "start", 5, Map.of());
        ok(id, "complete", 6, completion());
        authzJdbc.update(
                """
          insert into maint.wo_execution(wo_id,version,actor,acted_at,action,command,completion_id)
          select wo_id,20,?,clock_timestamp(),'feedback','{}'::jsonb,id from maint.wo_execution
          where wo_id=? and action='complete'
          """,
                users.approverUserId(),
                id);
        session = reviewer;
        act(id, "accept", 7, Map.of("reason", "原件不全")).andExpect(status().isConflict());
        assertThat(getOrder(id).path("availableActions").toString())
                .doesNotContain("accept", "accept-fail");
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(7);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_execution where wo_id=? and action='accept'",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    @DisplayName("AC-MAINT-009 逐轮关联完工、退回、再完工，规则后改不污染原轮")
    void frozenRounds() throws Exception {
        verified(List.of());
        var worker = session;
        var response = local();
        var acceptance = local();
        ok(id, "start", 5, Map.of());
        ok(id, "complete", 6, completion());
        session = response;
        ok(id, "feedback", 7, Map.of("reason", "核对旧轮"));
        session = acceptance;
        ok(id, "accept-fail", 8, Map.of("reason", "仍需处理"));
        session = worker;
        publish(
                "MAINT_ACCEPT",
                Map.of("levels", List.of(Map.of("name", "新规则", "signatureRequired", true))));
        ok(id, "complete", 9, completion());
        session = acceptance;
        act(id, "accept", 10, Map.of("reason", "不能借用")).andExpect(status().isConflict());
        session = response;
        ok(id, "feedback", 10, Map.of("reason", "本轮核实"));
        session = acceptance;
        ok(id, "accept", 11, Map.of("reason", "本轮通过"));
        assertThat(
                        authzJdbc.queryForList(
                                """
          select a.round_no from maint.wo_acceptance_round a join maint.wo_execution x on x.id=a.completion_id and x.wo_id=a.wo_id
          join maint.wo_execution f on f.completion_id=x.id and f.action='feedback'
          join maint.work_order w on w.id=a.wo_id
          where a.wo_id=? and a.level_snapshot->>'name'='属地验收' and a.rule_id::text=w.pinned->>'MAINT_ACCEPT'
          order by a.round_no
          """,
                                Integer.class,
                                id))
                .containsExactly(0, 1);
    }

    @Test
    @DisplayName("AC-MAINT-009 两级均有签认要求，第二级退回后须重新通过首级")
    void secondLevelRework() throws Exception {
        publish(
                "MAINT_ACCEPT",
                Map.of(
                        "levels",
                        List.of(
                                Map.of("name", "初验", "signatureRequired", true),
                                Map.of("name", "复验", "signatureRequired", true))));
        // B04：只有建单时计入故障统计的类型，关闭才生成案例候选。
        var previous =
                authzJdbc.queryForObject(
                        "select failure_counted from maint.wo_type where code='FAULT'",
                        Boolean.class);
        UUID work;
        try {
            authzJdbc.update("update maint.wo_type set failure_counted=true where code='FAULT'");
            work = pending();
        } finally {
            authzJdbc.update(
                    "update maint.wo_type set failure_counted=? where code='FAULT'", previous);
        }
        assertThat(
                        authzJdbc.queryForObject(
                                "select failure_counted from maint.work_order where id=?",
                                Boolean.class,
                                work))
                .isTrue();
        ok(work, "take", 4, Map.of());
        var worker = session;
        var feedback = local();
        var first = local();
        var second = local();
        verified(List.of());
        ok(work, "start", 5, Map.of());
        for (int version : List.of(6, 10)) {
            session = worker;
            ok(work, "complete", version, completion());
            session = feedback;
            ok(work, "feedback", version + 1, Map.of("reason", "现场核实"));
            session = first;
            verified(List.of());
            assertThat(
                            ok(work, "accept", version + 2, Map.of("reason", "初验通过"))
                                    .path("status")
                                    .asText())
                    .isEqualTo("PENDING_ACCEPTANCE");
            session = second;
            verified(List.of());
            assertThat(
                            ok(
                                            work,
                                            version == 6 ? "accept-fail" : "accept",
                                            version + 3,
                                            Map.of("reason", "复验意见"))
                                    .path("status")
                                    .asText())
                    .isEqualTo(version == 6 ? "IN_PROGRESS" : "CLOSED");
        }
        assertThat(
                        authzJdbc.queryForList(
                                "select level_no from maint.wo_acceptance_result where wo_id=? order by wo_version",
                                Integer.class,
                                work))
                .containsExactly(1, 2, 1, 2);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.fault_case where source_wo_id=?",
                                Integer.class,
                                work))
                .isOne();
    }
}

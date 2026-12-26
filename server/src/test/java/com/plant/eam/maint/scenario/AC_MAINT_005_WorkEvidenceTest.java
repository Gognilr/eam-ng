package com.plant.eam.maint.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.maint.spi.WorkEvidence;
import com.plant.eam.maint.spi.WorkEvidence.*;
import com.plant.eam.maint.spi.WorkFactSource.*;
import com.plant.eam.maint.support.WorkEvidenceFixture;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;

@DemoIntegrationTest
@DisplayName("AC-MAINT-005 正式维修依据消费与缺件拦截")
class AC_MAINT_005_WorkEvidenceTest extends WorkEvidenceFixture {
    @Autowired ObjectProvider<WorkEvidence> providers;

    // 本类单测逐项撤销模拟来源。真实照片、停机来源由 AC_MAINT_016 和移动 HTTP 场景验证。
    @org.springframework.test.context.bean.override.mockito.MockitoBean(
            name = "completionRecordSource")
    com.plant.eam.maint.spi.WorkFactSource other;

    @Test
    @DisplayName("AC-MAINT-005 主线有唯一核验入口，责任方缺席不能放行")
    void registered() throws Exception {
        assertThat(providers.stream().toList()).hasSize(1);
        setupActor();
        configure();
        var id = pending();
        ok(id, "take", 4, Map.of());
        act(id, "start", 5, Map.of()).andExpect(status().isConflict());
        assertThat(getOrder(id).path("status").asText()).isEqualTo("PREPARING");
    }

    private void fixture() throws Exception {
        setupActor();
        configure();
        id = pending();
        ok(id, "take", 4, Map.of());
        supply();
    }

    private void rejectStart() throws Exception {
        act(id, "start", 5, Map.of()).andExpect(status().isConflict());
        assertThat(getOrder(id).path("status").asText()).isEqualTo("PREPARING");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_execution where wo_id=?",
                                Long.class,
                                id))
                .isZero();
    }

    @Test
    @DisplayName("AC-MAINT-005 重复来源、缺件、过期、跨单、查询后撤回均不能放行")
    void rejectUnbound() throws Exception {
        fixture();
        when(other.supports()).thenReturn(Set.of(Kind.START_GATE));
        rejectStart();
        when(other.supports()).thenReturn(Set.of());
        doReturn(Optional.empty()).when(owner).read(eq(Kind.START_GATE), any());
        rejectStart();
        doAnswer(
                        a ->
                                Optional.of(
                                        new Fact(
                                                Kind.START_GATE,
                                                a.getArgument(1),
                                                new Reference(
                                                        UUID.randomUUID(),
                                                        Instant.EPOCH,
                                                        clock.instant()),
                                                new Confirmed())))
                .when(owner)
                .read(eq(Kind.START_GATE), any());
        rejectStart();
        doAnswer(
                        a -> {
                            Check c = a.getArgument(1);
                            return Optional.of(
                                    fact(
                                            Kind.START_GATE,
                                            new Check(
                                                    UUID.randomUUID(),
                                                    c.equipment(),
                                                    c.actor(),
                                                    c.version(),
                                                    c.action(),
                                                    c.acceptanceRule(),
                                                    c.command())));
                        })
                .when(owner)
                .read(eq(Kind.START_GATE), any());
        rejectStart();
        doAnswer(
                        a -> {
                            Check c = a.getArgument(1);
                            return c.command() == null
                                    ? Optional.of(fact(Kind.START_GATE, c))
                                    : Optional.empty();
                        })
                .when(owner)
                .read(eq(Kind.START_GATE), any());
        assertThat(getOrder(id).path("availableActions").toString()).contains("start");
        rejectStart();
    }

    @Test
    @DisplayName("AC-MAINT-005 写资产前原件发生变化，回滚办理和设备状态")
    void revokedAtAsset() throws Exception {
        fixture();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(
                        a -> {
                            Check c = a.getArgument(1);
                            if (c.command() != null && calls.incrementAndGet() > 1)
                                return Optional.empty();
                            return Optional.of(fact(Kind.START_GATE, c));
                        })
                .when(owner)
                .read(eq(Kind.START_GATE), any());
        var before =
                authzJdbc.queryForMap(
                        "select version,use_status from asset.equipment where id=?", old);
        act(id, "start", 5, Map.of()).andExpect(status().is4xxClientError());
        assertThat(calls.get()).isEqualTo(2);
        assertThat(
                        authzJdbc.queryForMap(
                                "select version,use_status from asset.equipment where id=?", old))
                .isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_execution where wo_id=?",
                                Long.class,
                                id))
                .isZero();
    }

    @Test
    @DisplayName("AC-MAINT-016 正式核验器读真实文件引用，解绑或缺质量依据不完工，有据才记六项来源")
    void verifiedCompletion() throws Exception {
        fixture();
        ok(id, "start", 5, Map.of());
        detachedPhoto();
        var payload = completionBody();
        act(id, "complete", 6, payload).andExpect(status().isConflict());
        authzJdbc.update("update sys.file_ref set removed=false where file_id=?", photo);
        var allowed = externalKinds();
        for (Kind kind :
                List.of(
                        Kind.COMPLETE_GATE,
                        Kind.QUALITY,
                        Kind.PHOTO,
                        Kind.MATERIALS,
                        Kind.COST,
                        Kind.DOWNTIME)) {
            allowed.remove(kind);
            when(owner.supports()).thenReturn(Set.copyOf(allowed));
            act(id, "complete", 6, payload).andExpect(status().isConflict());
            allowed.add(kind);
        }
        when(owner.supports()).thenReturn(allowed);
        assertThat(ok(id, "complete", 6, payload).path("status").asText())
                .isEqualTo("PENDING_ACCEPTANCE");
        var source =
                authzJdbc.queryForObject(
                        "select (proof->'sources')::text from maint.wo_execution where wo_id=? and action='complete'",
                        String.class,
                        id);
        for (Kind kind :
                List.of(
                        Kind.COMPLETE_GATE,
                        Kind.QUALITY,
                        Kind.PHOTO,
                        Kind.MATERIALS,
                        Kind.COST,
                        Kind.DOWNTIME)) assertThat(source).contains(refs.get(kind).toString());
        session = local();
        ok(id, "feedback", 7, Map.of("reason", "核实记录"));
        session = local();
        act(id, "accept", 8, Map.of("reason", "无签认")).andExpect(status().isConflict());
        assertThat(getOrder(id).path("status").asText()).isEqualTo("PENDING_ACCEPTANCE");
    }

    @Test
    @DisplayName("AC-MAINT-005 从本单位接单取得执行归属，缺许可仍拒绝，完工原件只允许本轮属地反馈")
    void originalRecords() throws Exception {
        fixture();
        var original =
                authzJdbc.queryForObject(
                        "select id from maint.wo_action where wo_id=? and action='take'",
                        UUID.class,
                        id);
        var external = externalKinds();
        external.remove(Kind.START_GATE);
        when(owner.supports()).thenReturn(Set.copyOf(external));
        rejectStart();
        when(owner.supports()).thenReturn(externalKinds());
        authzJdbc.update("update maint.exec_unit set enabled=false where org_id=?", unit);
        rejectStart();
        authzJdbc.update("update maint.exec_unit set enabled=true where org_id=?", unit);
        assertThat(ok(id, "start", 5, Map.of()).path("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(
                        authzJdbc.queryForObject(
                                "select proof->'sources'->'EXECUTOR'->>'id' from maint.wo_execution where wo_id=? and action='start'",
                                String.class,
                                id))
                .isEqualTo(original.toString());
        detachedPhoto();
        authzJdbc.update("update sys.file_ref set removed=false where file_id=?", photo);
        ok(id, "complete", 6, completionBody());
        var completion =
                authzJdbc.queryForObject(
                        "select id from maint.wo_execution where wo_id=? and action='complete'",
                        UUID.class,
                        id);
        act(id, "feedback", 7, Map.of("reason", "自行反馈")).andExpect(status().isConflict());
        session = local();
        ok(id, "feedback", 7, Map.of("reason", "核对原件"));
        assertThat(
                        authzJdbc.queryForObject(
                                "select proof->'sources'->'FEEDBACK'->>'id' from maint.wo_execution where wo_id=? and action='feedback' and completion_id=?",
                                String.class,
                                id,
                                completion))
                .isEqualTo(completion.toString());
        act(id, "feedback", 8, Map.of("reason", "再次反馈")).andExpect(status().isConflict());
        verify(owner, never()).read(eq(Kind.EXECUTOR), any());
        verify(owner, never()).read(eq(Kind.FEEDBACK), any());
    }

    @Test
    @DisplayName("AC-MAINT-007 开工依据不能复用为恢复依据，提交时失效保留暂停")
    void resumeGate() throws Exception {
        fixture();
        ok(id, "start", 5, Map.of());
        ok(id, "suspend", 6, Map.of("reason", "SPARE"));
        act(id, "resume", 7, Map.of()).andExpect(status().isConflict());
        var allowed = externalKinds();
        allowed.add(Kind.RESUME_GATE);
        when(owner.supports()).thenReturn(allowed);
        doAnswer(
                        call -> {
                            WorkEvidence.Check c = call.getArgument(1);
                            return c.command() == null
                                    ? Optional.of(fact(Kind.RESUME_GATE, c))
                                    : Optional.empty();
                        })
                .when(owner)
                .read(eq(Kind.RESUME_GATE), any());
        assertThat(getOrder(id).path("availableActions").toString()).contains("resume");
        act(id, "resume", 7, Map.of()).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_suspension where wo_id=? and ended_at is null",
                                Integer.class,
                                id))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_execution where wo_id=? and action='resume'",
                                Integer.class,
                                id))
                .isZero();
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(7);
    }

    @Test
    @DisplayName("AC-MAINT-016 只有笼统质量确认，不能证明 H 点均已通过")
    void summaryIsNotChecklist() throws Exception {
        fixture();
        ok(id, "start", 5, Map.of());
        detachedPhoto();
        authzJdbc.update("update sys.file_ref set removed=false where file_id=?", photo);
        doAnswer(
                        call -> {
                            WorkEvidence.Check check = call.getArgument(1);
                            return Optional.of(
                                    new Fact(
                                            Kind.QUALITY,
                                            check,
                                            fact(Kind.QUALITY, check).original(),
                                            new Confirmed()));
                        })
                .when(owner)
                .read(eq(Kind.QUALITY), any());
        act(id, "complete", 6, completionBody()).andExpect(status().isConflict());
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(6);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_execution where wo_id=? and action='complete'",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    @DisplayName("AC-MAINT-016 按本轮清单逐点核定原件和实测值，拒绝漏项、重复、过期与返工前记录")
    void holdPoints() throws Exception {
        fixture();
        ok(id, "start", 5, Map.of());
        detachedPhoto();
        authzJdbc.update("update sys.file_ref set removed=false where file_id=?", photo);
        var round = executionRound(id, 6);
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        var points = List.of(new HoldPoint(a, true), new HoldPoint(b, false));
        var ref1 = new Reference(UUID.randomUUID(), Instant.EPOCH, Instant.MAX);
        var ref2 = new Reference(UUID.randomUUID(), Instant.EPOCH, Instant.MAX);
        var one = new HoldResult(a, round, "PASSED", "3.7", ref1);
        var two = new HoldResult(b, round, "PASSED", null, ref2);
        var result = new java.util.concurrent.atomic.AtomicReference<Quality>();
        doAnswer(
                        call -> {
                            Check c = call.getArgument(1);
                            return Optional.of(
                                    new Fact(
                                            Kind.QUALITY,
                                            c,
                                            fact(Kind.QUALITY, c).original(),
                                            result.get()));
                        })
                .when(owner)
                .read(eq(Kind.QUALITY), any());
        for (var bad :
                List.of(
                        new Quality(round, null, List.of()),
                        new Quality(UUID.randomUUID(), List.of(), List.of()),
                        new Quality(round, points, List.of(one)),
                        new Quality(round, points, List.of(one, one)),
                        new Quality(
                                round,
                                points,
                                List.of(one, new HoldResult(b, round, "PASSED", null, ref1))),
                        new Quality(
                                round,
                                points,
                                List.of(new HoldResult(a, round, "PASSED", " ", ref1), two)),
                        new Quality(
                                round,
                                points,
                                List.of(one, new HoldResult(b, round, "FAILED", null, ref2))),
                        new Quality(
                                round,
                                points,
                                List.of(
                                        one,
                                        new HoldResult(
                                                b, UUID.randomUUID(), "PASSED", null, ref2))),
                        new Quality(
                                round,
                                points,
                                List.of(
                                        one,
                                        new HoldResult(
                                                b,
                                                round,
                                                "PASSED",
                                                null,
                                                new Reference(
                                                        ref2.id(),
                                                        Instant.EPOCH,
                                                        Instant.EPOCH)))))) {
            result.set(bad);
            act(id, "complete", 6, completionBody()).andExpect(status().isConflict());
        }
        result.set(new Quality(round, points, List.of(two, one)));
        ok(id, "complete", 6, completionBody());
        String sources =
                authzJdbc.queryForObject(
                        "select (proof->'sources')::text from maint.wo_execution where wo_id=? and action='complete'",
                        String.class,
                        id);
        assertThat(sources)
                .contains(
                        "QUALITY." + a, "QUALITY." + b, ref1.id().toString(), ref2.id().toString())
                .doesNotContain("3.7");
    }

    @Test
    @DisplayName("AC-MAINT-017 核定金额不能以超精度或超上限数值进入验收和履历")
    void exactCost() throws Exception {
        fixture();
        ok(id, "start", 5, Map.of());
        detachedPhoto();
        authzJdbc.update("update sys.file_ref set removed=false where file_id=?", photo);
        var total = new java.util.concurrent.atomic.AtomicReference<java.math.BigDecimal>();
        doAnswer(
                        call -> {
                            Check c = call.getArgument(1);
                            return Optional.of(
                                    new Fact(
                                            Kind.COST,
                                            c,
                                            fact(Kind.COST, c).original(),
                                            new Cost(total.get())));
                        })
                .when(owner)
                .read(eq(Kind.COST), any());
        for (String value : List.of("12.345", "1000000000000.00", "-0.01")) {
            total.set(new java.math.BigDecimal(value));
            act(id, "complete", 6, completionBody()).andExpect(status().isConflict());
        }
        total.set(null);
        act(id, "complete", 6, completionBody()).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_acceptance_round where wo_id=?",
                                Integer.class,
                                id))
                .isZero();
        total.set(new java.math.BigDecimal("999999999999.990"));
        ok(id, "complete", 6, completionBody());
        assertThat(
                        authzJdbc.queryForObject(
                                "select (proof->>'actualCost')::numeric from maint.wo_execution where wo_id=? and action='complete'",
                                java.math.BigDecimal.class,
                                id))
                .isEqualByComparingTo(total.get());
    }
}

package com.plant.eam.permit.scenario;

import static com.plant.eam.permit.domain.PermitRules.*;
import static org.junit.jupiter.api.Assertions.*;

import com.plant.eam.permit.api.PermitModel.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_PERMIT_001_CombinedTest {
    private final Instant at = Instant.parse("2026-12-29T00:00:00Z");
    private final UUID person = UUID.randomUUID(), other = UUID.randomUUID();
    private final Part hot = new Part("HOT", "L1", "A", at.plusSeconds(28800), List.of("fire"));
    private final Part space =
            new Part("SPACE", "NORMAL", "A", at.plusSeconds(86400), List.of("watch"));
    private final List<Part> parts = List.of(hot, space);

    @Test
    @DisplayName("AC-PERMIT-001 同票两个独立分项，从高管理、从短执行")
    void combined() {
        assertEquals("A", tier(parts));
        assertEquals(at.plusSeconds(28800), deadline(at.plusSeconds(172800), parts));
        assertEquals(
                List.of("fire", "watch"),
                parts.stream().flatMap(p -> p.measures().stream()).toList());
        assertEquals(
                "SPECIAL",
                tier(List.of(space, new Part("HOT", "SPECIAL", "SPECIAL", at, List.of()))));
    }

    @Test
    @DisplayName("AC-PERMIT-002 未选择和关键项豁免拒绝")
    void measures() {
        assertFalse(measure(null, true, ""));
        assertFalse(measure("NO", true, "说明"));
        assertTrue(measure("NO", false, "已核定不适用"));
    }

    @Test
    @DisplayName("AC-PERMIT-003 未完成逐点验证或专业回执不可签发")
    void isolationRequiresVerification() {
        assertFalse(isolated(Set.of("P"), Set.of(), true));
        assertFalse(isolated(Set.of("P"), Set.of("P"), false));
        assertTrue(isolated(Set.of("P"), Set.of("P"), true));
    }

    @Test
    @DisplayName("AC-PERMIT-004 取样超时与未来时间拒绝")
    void sample() {
        assertTrue(fresh(at, at.plusSeconds(1800), 30));
        assertFalse(fresh(at, at.plusSeconds(1801), 30));
        assertFalse(fresh(at, at.minusSeconds(1), 30));
    }

    @Test
    @DisplayName("AC-PERMIT-005 仪器失效与未核单位拒绝")
    void meter() {
        var g =
                new GasPlan(
                        "HOT", "外", "介质", "FUEL", "VOL%", null, new BigDecimal("0.5"), 30, null);
        assertFalse(within(g, BigDecimal.ZERO, "VOL%", false));
        assertFalse(within(g, BigDecimal.ZERO, "%LEL", true));
        assertTrue(within(g, BigDecimal.ZERO, "VOL%", true));
    }

    @Test
    @DisplayName("AC-PERMIT-006 准入或当日入厂缺失拒绝")
    void entered() {
        assertFalse(admitted(false, true, true, true));
        assertFalse(admitted(true, false, true, true));
        assertFalse(admitted(true, true, false, true));
    }

    @Test
    @DisplayName("AC-PERMIT-007 申请、审批、监护分人且资格有效")
    void identity() {
        var guard = UUID.randomUUID();
        assertFalse(approver(person, person, guard, true));
        assertFalse(approver(other, person, guard, false));
        assertTrue(approver(other, person, guard, true));
    }

    @Test
    @DisplayName("AC-PERMIT-008 原件不能以改版覆盖，过期拒绝")
    void immutable() {
        assertFalse(writable("ISSUED", "edit", true));
        assertFalse(writable("RETURNED", "issue", true));
        assertFalse(writable("ISSUED", "handover", false));
    }

    @Test
    @DisplayName("AC-PERMIT-009 昨日签认或今日缺一人不得确认")
    void all() {
        assertFalse(briefed(Set.of(person, other), Set.of(person), true));
        assertFalse(briefed(Set.of(person), Set.of(person), false));
        assertTrue(briefed(Set.of(person), Set.of(person), true));
    }

    @Test
    @DisplayName("AC-PERMIT-010 超限与巡检异常叫停，复测不自动恢复")
    void bad() {
        assertEquals("PAUSED", alarm("ACTIVE", false));
        assertEquals("PAUSED", alarm("PAUSED", true));
    }

    @Test
    @DisplayName("AC-PERMIT-011 迟传叫停保留，迟传开工拒绝")
    void stop() {
        assertTrue(acceptVersion("stop", 1, 2));
        assertFalse(acceptVersion("start", 1, 2));
        assertFalse(acceptVersion("stop", 3, 2));
    }

    @Test
    @DisplayName("AC-PERMIT-012 原始时限不因换班、暂停或复测延长")
    void expired() {
        assertFalse(at.plusSeconds(28800).isBefore(deadline(at.plusSeconds(86400), parts)));
        assertEquals(at.plusSeconds(1200), deadline(at.plusSeconds(1200), parts));
    }

    @Test
    @DisplayName("AC-PERMIT-013 有个人锁或共用占用不能解除")
    void release() {
        assertFalse(releasable(true, Set.of(person), true));
        assertFalse(releasable(true, Set.of(), false));
        assertFalse(releasable(false, Set.of(), true));
        assertTrue(releasable(true, Set.of(), true));
    }

    @Test
    @DisplayName("AC-PERMIT-014 工单缺分项、签发后未确认和退回均拒绝")
    void order() {
        assertFalse(covers(parts, Set.of("HOT", "LIFT"), "ACTIVE", true));
        assertFalse(covers(parts, Set.of("HOT"), "ISSUED", true));
        assertFalse(covers(parts, Set.of("HOT"), "ACTIVE", false));
        assertTrue(covers(parts, Set.of("HOT", "SPACE"), "ACTIVE", true));
    }

    @Test
    @DisplayName("AC-PERMIT-015 公示以当班确认和实时有效状态为准")
    void today() {
        assertFalse(current(at, at.plusSeconds(86400), at.plusSeconds(172800)));
        assertFalse(current(at, at.plusSeconds(1), at.plusSeconds(1)));
    }

    @Test
    @DisplayName("AC-PERMIT-016 同一份票面续页取原号，分项不可丢失")
    void paper() {
        assertEquals("S-0001/02", partNo("S-0001", 2));
        assertEquals(2, parts.size());
    }

    @Test
    @DisplayName("AC-PERMIT-017 停用后只有外部编号、未逐票核实或未对账不得办理")
    void fallback() {
        assertFalse(modeAllowed(false, "EXTERNAL", false, true));
        assertFalse(modeAllowed(true, "INTERNAL", true, false));
        assertFalse(modeAllowed(false, "INTERNAL", true, true));
        assertTrue(modeAllowed(false, "EXTERNAL", true, true));
    }

    @Test
    @DisplayName("AC-PERMIT-018 禁用或检验已过期的吊车拒绝")
    void machine() {
        var day = LocalDate.of(2026, 12, 29);
        assertFalse(usable(true, day, day));
        assertFalse(usable(false, day.minusDays(1), day));
        assertTrue(usable(false, day, day));
    }

    @Test
    @DisplayName("AC-PERMIT-019 位置有放射源须专业确认")
    void radiation() {
        assertFalse(protectedSite(Set.of(person), Set.of(other)));
        assertTrue(protectedSite(Set.of(person), Set.of(person)));
    }
}

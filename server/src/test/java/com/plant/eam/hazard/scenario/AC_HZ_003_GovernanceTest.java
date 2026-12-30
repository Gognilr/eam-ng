package com.plant.eam.hazard.scenario;

import static com.plant.eam.hazard.domain.GovernanceRules.*;
import static org.junit.jupiter.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.inspection.domain.AnomalyRules;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_HZ_003_GovernanceTest {
    @Test
    @DisplayName("AC-HZ-003 重大确认必须勾选有效条目且不重复")
    void criterion() {
        assertThrows(BizException.class, () -> criteria(List.of()));
        assertThrows(BizException.class, () -> criteria(List.of("C", "C")));
        assertEquals(List.of("C"), criteria(List.of("C")));
    }

    @Test
    @DisplayName("AC-HZ-004 方案和五落实逐一缺项拒绝")
    void missing() {
        for (int i = 0; i < 5; i++) {
            var fields = new ArrayList<>(Collections.nCopies(5, "齐全"));
            fields.set(i, " ");
            assertThrows(BizException.class, () -> plan(fields, 1));
        }
        assertThrows(BizException.class, () -> plan(Collections.nCopies(5, "齐全"), 0));
    }

    @Test
    @DisplayName("AC-HZ-005 预检后状态变化或未落实临时措施不能正式转办")
    void convert() {
        assertFalse(convertible("PENDING_RECTIFY", null));
        assertFalse(convertible("RECTIFYING", OffsetDateTime.now(Clock.systemUTC())));
        assertTrue(convertible("PENDING_RECTIFY", OffsetDateTime.now(Clock.systemUTC())));
    }

    @Test
    @DisplayName("AC-HZ-006 仅有效整改目标的较新关闭到待验收，退回重办，抢修不能销号")
    void incoming() {
        UUID target = UUID.randomUUID();
        assertNull(progress(target, UUID.randomUUID(), 0, 1, "CLOSED", false));
        assertNull(progress(target, target, 1, 1, "CLOSED", false));
        assertNull(progress(target, target, 2, 1, "CLOSED", false));
        assertEquals("PENDING_ACCEPT", progress(target, target, 0, 1, "CLOSED", false));
        assertEquals("PENDING_EVALUATION", progress(target, target, 0, 1, "CLOSED", true));
        assertEquals("PENDING_RECTIFY", outcome(false, "重新整改"));
        assertThrows(BizException.class, () -> outcome(false, " "));
        for (String state : List.of("CLOSED", "CANCELLED", "VOIDED", "PENDING_RECTIFY")) {
            assertNull(AnomalyRules.response("WO", state, true));
            assertNull(AnomalyRules.response("HAZARD", state, true));
        }
    }

    @Test
    @DisplayName("AC-HZ-007 超期按属地自然日计算，分别提供一天、三天升级事实")
    void overdue() {
        var due = OffsetDateTime.parse("2026-12-01T12:00+08:00");
        assertEquals(1, days(due, due.plusDays(1)));
        assertEquals(3, days(due, due.plusDays(3)));
    }

    @Test
    @DisplayName("AC-HZ-008 记分必须来自确认的作业行为，拒绝错配和内部人员外部记分")
    void worker() {
        assertFalse(charge("BEHAVIOR", null));
        assertThrows(BizException.class, () -> charge("EQUIP", UUID.randomUUID()));
        assertTrue(charge("BEHAVIOR", UUID.randomUUID()));
    }

    @Test
    @DisplayName("AC-HZ-009 调分只计差额，重投不重复，重大另计")
    void points() {
        assertEquals(new BigDecimal("-2"), adjust(new BigDecimal("3"), new BigDecimal("5")));
        assertEquals(BigDecimal.ZERO, adjust(BigDecimal.TEN, BigDecimal.TEN));
        assertTrue(bonus(true, true, false));
        assertFalse(bonus(true, true, true));
    }

    @Test
    @DisplayName("AC-HZ-010 关闭后不得因确认重大产生新积分")
    void disabled() {
        assertFalse(bonus(false, true, false));
    }

    @Test
    @DisplayName("AC-HZ-011 排查措施的 LEC 评级按配置边界且拒绝非候选因子")
    void risk() {
        var factors = List.of(List.of(BigDecimal.TEN), List.of(new BigDecimal("7")));
        assertEquals(
                "LOW",
                assess(
                                factors,
                                List.of(BigDecimal.TEN, new BigDecimal("7")),
                                null,
                                List.of(
                                        new BigDecimal("70"),
                                        new BigDecimal("160"),
                                        new BigDecimal("320")))
                        .level());
        assertThrows(
                BizException.class,
                () ->
                        assess(
                                factors,
                                List.of(BigDecimal.ONE, BigDecimal.TEN),
                                null,
                                List.of(BigDecimal.ONE, BigDecimal.TEN, new BigDecimal("50"))));
    }

    @Test
    @DisplayName("AC-HZ-013 不可见、无问题、部分销号均不能出反馈")
    void feedback() {
        assertFalse(reportable(0, List.of()));
        assertFalse(reportable(2, List.of("CLOSED")));
        assertFalse(reportable(2, List.of("CLOSED", "PENDING_ACCEPT")));
        assertTrue(reportable(2, List.of("CLOSED", "CLOSED")));
    }
}

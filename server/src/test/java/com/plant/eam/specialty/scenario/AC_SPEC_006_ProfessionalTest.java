package com.plant.eam.specialty.scenario;

import static com.plant.eam.specialty.domain.ProfessionalRules.*;
import static org.junit.jupiter.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.moc.api.MocApi.MocStatus;
import com.plant.eam.specialty.api.MeterValidityApi.MeterValidity;
import com.plant.eam.specialty.api.ProfessionalModel.*;
import com.plant.eam.specialty.domain.ProfessionalRules.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_SPEC_006_ProfessionalTest {
    final UUID key = UUID.randomUUID();
    final LocalDate day = LocalDate.of(2026, 1, 1);
    final OffsetDateTime start = day.atStartOfDay().atOffset(ZoneOffset.ofHours(8));

    static BigDecimal n(String value) {
        return new BigDecimal(value);
    }

    @Test
    @DisplayName("AC-SPEC-006 电气逐项判定，缺项和替换单位不得通过，失败提供整改")
    void items() {
        var limits =
                List.of(
                        new Standard("接地", "Ω", null, n("5")),
                        new Standard("绝缘", "MΩ", n("1"), null));
        assertFalse(passed(limits, List.of(n("6"), n("1"))));
        assertTrue(passed(limits, List.of(n("5"), n("1"))));
        assertThrows(BizException.class, () -> passed(limits, List.of(n("1"))));
        assertThrows(BizException.class, () -> passed(limits, Arrays.asList(null, n("1"))));
        assertThrows(
                BizException.class,
                () -> passed(List.of(new Standard("绝缘", "", null, n("5"))), List.of(n("1"))));
    }

    @Test
    @DisplayName("AC-SPEC-009 未审批、换版本或换变更不允许实施，摘除跨月按恢复时刻计算")
    void change() {
        assertThrows(
                BizException.class,
                () -> approved(key, 3, new MocStatus(key, 3, "DRAFT", "L", false, false, "M")));
        var proof = new MocStatus(key, 3, "IMPLEMENTING", "L", true, false, "M");
        assertThrows(BizException.class, () -> approved(key, 2, proof));
        assertThrows(BizException.class, () -> approved(UUID.randomUUID(), 3, proof));
        assertEquals("M", approved(key, 3, proof));
        var end = start.plusDays(3);
        assertFalse(inService(start, true, List.of(new Outage(start.minusDays(2), end))));
        assertTrue(inService(end, true, List.of(new Outage(start.minusDays(2), end))));
        assertFalse(inService(end, true, List.of(new Outage(start, null))));
        assertNull(inService(start, null, List.of()));
    }

    @Test
    @DisplayName("AC-SPEC-010 同点短长期速率与寿命，换段换单位及首读不推算")
    void thickness() {
        var p = new SpecPlan();
        p.segment = "一段";
        p.unit = "mm";
        p.method = "超声";
        p.baseline = day.minusYears(2);
        p.original = n("12");
        p.minimum = n("7");
        var prior = new Sample("一段", "mm", "超声", day.minusYears(1), n("11"));
        var trend = trend(p, prior, day, n("9"));
        assertEquals(0, n("2").compareTo(trend.shortRate()));
        assertEquals(0, n("1.5").compareTo(trend.longRate()));
        assertEquals(0, n("1").compareTo(trend.life()));
        assertNull(trend(p, null, day, n("9")));
        assertNull(trend(p, prior, day.minusYears(1), n("9")));
        p.segment = "二段";
        assertNull(trend(p, prior, day, n("9")));
        p.segment = "一段";
        p.unit = "cm";
        assertNull(trend(p, prior, day, n("9")));
    }

    @Test
    @DisplayName("AC-SPEC-011 超限才泄漏，复测仍须有效检定")
    void leak() {
        assertFalse(leaks(n("500.0"), n("500")));
        assertTrue(leaks(n("500.1"), n("500")));
        assertThrows(
                BizException.class,
                () ->
                        certificate(
                                key,
                                day,
                                new MeterValidity(key, false, "失效", day, day, null, key, "模拟")));
        assertEquals(
                key,
                certificate(
                        key, day, new MeterValidity(key, true, "有效", day, day, "合格", key, "模拟")));
        assertThrows(
                BizException.class,
                () ->
                        certificate(
                                key,
                                day.plusDays(1),
                                new MeterValidity(key, true, "有效", day, day, "合格", key, "模拟")));
    }

    @Test
    @DisplayName("AC-SPEC-012 焊接项目与证书同时有效，复检不覆盖首检")
    void welding() {
        assertFalse(qualified(false, true));
        assertFalse(qualified(true, false));
        assertTrue(qualified(true, true));
        assertFalse(firstPass(firstPass(null, false), true));
        assertNull(rate(0, 0));
        assertEquals(0, n("50").compareTo(rate(1, 2)));
    }

    @Test
    @DisplayName("AC-SPEC-013 原位置越界或换装时不得取用放射源记录")
    void location() {
        assertThrows(BizException.class, () -> samePlace(key, key, key, UUID.randomUUID()));
        assertThrows(BizException.class, () -> samePlace(key, UUID.randomUUID(), key, key));
        assertThrows(BizException.class, () -> samePlace(null, null, key, key));
    }
}

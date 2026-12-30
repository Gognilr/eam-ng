package com.plant.eam.report.scenario;

import static org.junit.jupiter.api.Assertions.*;

import com.plant.eam.report.api.TrialApi.*;
import com.plant.eam.report.domain.Trial;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_RPT_001_TrialTest {
    final UUID org = UUID.randomUUID(), machine = UUID.randomUUID();
    final List<Fact> facts = new ArrayList<>();

    Fact add(String kind, String state, String detail, int value) {
        var row =
                new Fact(
                        kind,
                        UUID.randomUUID(),
                        machine,
                        org,
                        null,
                        "M",
                        "PRODUCTION",
                        state,
                        detail,
                        BigDecimal.valueOf(value),
                        null,
                        null,
                        "017",
                        null);
        facts.add(row);
        return row;
    }

    void expect(String code, int top, int bottom) {
        var m =
                Trial.compute(facts).stream()
                        .filter(v -> v.code().equals(code))
                        .findFirst()
                        .orElseThrow();
        assertEquals(0, m.numerator().compareTo(BigDecimal.valueOf(top)));
        assertEquals(0, m.denominator().compareTo(BigDecimal.valueOf(bottom)));
    }

    @Test
    @DisplayName("AC-RPT-001 旧口径运行除总数，新口径完好除在册")
    void rates() {
        add("EQUIPMENT", "RUNNING", "GOOD", 0);
        add("EQUIPMENT", "STANDBY", "GOOD", 0);
        add("EQUIPMENT", "IDLE", "POOR", 0);
        add("EQUIPMENT", "SEALED", "GOOD", 0);
        expect("EQ_GOOD_RATE_NEW", 2, 3);
        expect("EQ_GOOD_RATE_OLD", 1, 4);
    }

    @Test
    @DisplayName("AC-RPT-003 100 个静点，重传与同点多次观察分开，三轮验收两行料")
    void grain() {
        add("SEAL", "STATIC", null, 100);
        for (int n = 0; n < 10; n++) facts.add(add("LEAK", "STATIC", "P1", 1));
        for (int n = 0; n < 3; n++) add("ROUND", "DONE", null, 1);
        add("PART", "kg", null, 2);
        add("PART", "kg", null, 1);
        add("WO", "CLOSED", "FAULT", 1);
        add("COST", "CLOSED", "含料", 1200);
        expect("MAINT_COST", 1200, 1);
        expect("LEAK_RATE_STATIC", 10, 100);
        expect("WO_COUNT", 1, 1);
        expect("PART_LINES", 2, 1);
        expect("ACCEPTANCE_ROUNDS", 3, 1);
        assertNull(
                Trial.compute(facts).stream()
                        .filter(v -> v.code().equals("LEAK_RATE_DYNAMIC"))
                        .findFirst()
                        .orElseThrow()
                        .value());
    }

    @Test
    @DisplayName("AC-RPT-004 属地专业域按同一授权，禁止拼接")
    void range() {
        var f = add("EQUIPMENT", "STANDBY", "GOOD", 1);
        var g =
                new com.plant.eam.common.security.ScopeFilter(
                        UUID.randomUUID(), "REPORT", Set.of(UUID.randomUUID()), false);
        assertFalse(Trial.visible(g, f));
        assertTrue(
                Trial.visible(
                        new com.plant.eam.common.security.ScopeFilter(
                                g.userId(), "REPORT", Set.of(org), false),
                        f));
    }

    @Test
    @DisplayName("AC-RPT-003 同台多专业独立分母，同一应检项复检去重，撤回不计")
    void compliance() {
        facts.add(add("COMPLIANCE", "DONE", "SE_INSPECTION", 1));
        add("COMPLIANCE", "RECTIFY", "SV_CALIBRATION", 0);
        add("COMPLIANCE", "CANCELLED", "SE_INSPECTION", 0);
        expect("SE_ON_TIME_RATE", 1, 1);
        expect("SV_ON_TIME_RATE", 0, 1);
    }

    @Test
    @DisplayName("AC-RPT-004 两个不完整范围不能拼成同一授权")
    void correlated() {
        var row = add("EQUIPMENT", "RUNNING", "GOOD", 1);
        var one =
                new com.plant.eam.common.security.ScopeGrant(
                        Set.of(org), false, Set.of("OTHER"), false, Set.of(), true);
        var two =
                new com.plant.eam.common.security.ScopeGrant(
                        Set.of(UUID.randomUUID()), false, Set.of("M"), false, Set.of(), true);
        var scope =
                new com.plant.eam.common.security.ScopeFilter(
                        UUID.randomUUID(), "REPORT", List.of(one, two), Set.of());
        assertFalse(Trial.visible(scope, row));
    }

    @Test
    @DisplayName("V01、03、06、09 同一泵的两个专业单按原标记，合单不吞到期项")
    void originalOrders() {
        add("RUNTIME", "VALID", "第一天", 300);
        add("FAILURE", "CLOSED", "FAULT", 1);
        add("FAILURE", "CLOSED", "FAULT", 1);
        add("FAILURE", "CLOSED", "PM", 0);
        add("DOWNTIME", "CLOSED", "第一专业", 60);
        add("DOWNTIME", "CLOSED", "第二专业", 40);
        add("PM_DUE", "DONE", "PM_ITEM", 1);
        add("PM_DUE", "DEFERRED", "PM_ITEM", 0);
        add("PM_DUE", "DONE", "PM_ITEM", 1);
        add("PM_DUE", "OPEN", "CONDITION", 0);
        expect("PM_ON_TIME_RATE", 2, 3);
        expect("FAILURE_COUNT", 2, 1);
        expect("FAILURE_DOWNTIME", 100, 1);
        expect("MTBF", 300, 2);
        var mttr =
                Trial.compute(facts).stream()
                        .filter(m -> "MTTR".equals(m.code()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(0, mttr.value().compareTo(new BigDecimal("0.833333")));
    }

    @Test
    @DisplayName("V04、07、11 备用不推断装置停车，迟传保留原实物")
    void historic() {
        add("DOWNTIME", "FAULT", null, 70);
        var late = add("OBSERVATION", "LATE", "017", 1);
        add("INSTALL", "042", null, 1);
        expect("UNPLANNED_SHUTDOWN_COUNT", 0, 1);
        assertNull(
                Trial.compute(facts).stream()
                        .filter(m -> "UNPLANNED_SHUTDOWN_COUNT".equals(m.code()))
                        .findFirst()
                        .orElseThrow()
                        .value());
        assertEquals(machine, late.equipment());
        assertEquals("017", late.reference());
    }
}

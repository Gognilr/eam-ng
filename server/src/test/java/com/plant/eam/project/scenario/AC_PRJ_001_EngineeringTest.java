package com.plant.eam.project.scenario;

import static org.junit.jupiter.api.Assertions.*;

import com.plant.eam.project.domain.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_PRJ_001_EngineeringTest {
    static final LocalDate DAY = LocalDate.of(2026, 12, 1);

    @Test
    @DisplayName("AC-PRJ-001 维修项目跳过未启用环节")
    void route() {
        assertEquals(
                "PREPARE",
                ProjectRules.next(List.of("APPLY", "APPROVAL", "PREPARE", "EXECUTE"), "APPROVAL"));
    }

    @Test
    @DisplayName("AC-PRJ-002 技改准备要同版双交底和有效变更")
    void readiness() {
        assertFalse(ProjectRules.ready(true, false, 2, 2, 2));
        assertFalse(ProjectRules.ready(true, true, 2, 1, 2));
        assertFalse(ProjectRules.ready(true, true, 2, 2, 0));
        assertTrue(ProjectRules.ready(true, true, 2, 2, 2));
    }

    @Test
    @DisplayName("AC-PRJ-003 中标不能替代名录准入")
    void company() {
        assertFalse(ProjectRules.admitted(false, false));
        assertFalse(ProjectRules.admitted(true, true));
    }

    @Test
    @DisplayName("AC-PRJ-012 预算外不追加审批，合同内分解和负签证仍按原式")
    void expenses() {
        assertEquals(
                new BigDecimal("123"),
                ProjectRules.total(
                        List.of(
                                new BigDecimal("100"),
                                new BigDecimal("20"),
                                new BigDecimal("5"),
                                new BigDecimal("-2"))));
    }

    @Test
    @DisplayName("AC-PRJ-013 现场签名拒绝手机、缺手写与照片未确认")
    void tablet() {
        assertFalse(ProjectRules.signable("PHONE", true, true, true));
        assertFalse(ProjectRules.signable("EX_PAD", true, false, true));
        assertFalse(ProjectRules.signable("EX_PAD", false, true, true));
        assertTrue(ProjectRules.signable("EX_PAD", true, true, true));
    }

    @Test
    @DisplayName("AC-PRJ-014 来源工单、版本与设备不可替换")
    void transfer() {
        var key = UUID.randomUUID();
        assertFalse(ProjectRules.bound(key, key, 5, 4));
        assertFalse(ProjectRules.bound(key, UUID.randomUUID(), 5, 5));
        assertTrue(ProjectRules.bound(key, key, 5, 5));
    }
}

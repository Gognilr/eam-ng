package com.plant.eam.specialty.scenario;

import static com.plant.eam.specialty.domain.ComplianceRules.*;
import static org.junit.jupiter.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_SPEC_001_ComplianceTest {
    final LocalDate today = LocalDate.of(2026, 12, 29);

    @Test
    @DisplayName("AC-SPEC-001 年度和定期独立，报告优先，提醒不代替检验")
    void due() {
        assertEquals(today.plusMonths(12), next(today, null, 12));
        assertEquals(today.plusDays(50), next(today, today.plusDays(50), 36));
        for (int d : List.of(90, 30, 7))
            assertTrue(remind(today, today.plusDays(d), List.of(90, 30, 7)));
        assertFalse(remind(today, today.plusDays(10), List.of(90, 30, 7)));
    }

    @Test
    @DisplayName("AC-SPEC-002 停机项目只入池一次，复查不生成新应检")
    void pool() {
        assertTrue(needsPool(true, null));
        assertFalse(needsPool(true, UUID.randomUUID()));
        assertFalse(needsPool(false, null));
        assertEquals("RECTIFY", decision("FAIL"));
        assertEquals("RECTIFY", decision("CONDITIONAL"));
        assertEquals("DONE", decision("PASS"));
    }

    @Test
    @DisplayName("AC-SPEC-003 开关关闭、非适用、未到期和复检恢复")
    void guard() {
        assertTrue(block(true, true, today.minusDays(1), today));
        assertFalse(block(true, true, today, today));
        assertFalse(block(false, true, today.minusDays(1), today));
        assertFalse(block(true, false, today.minusDays(1), today));
        assertFalse(block(true, true, today.plusDays(30), today));
        assertFalse(active("SEALED"));
        assertFalse(active("SCRAPPED"));
    }

    @Test
    @DisplayName("AC-SPEC-004 送出、返回、标识与关闭禁止越序")
    void returns() {
        assertEquals("SENT", shipping("DRAFT", "send"));
        assertEquals("RETURNED", shipping("SENT", "return"));
        assertEquals("CLOSED", shipping("RETURNED", "close"));
        assertThrows(BizException.class, () -> shipping("SENT", "close"));
        assertFalse(qualified("DOWNGRADED", "QUALIFIED"));
    }

    @Test
    @DisplayName("AC-SPEC-005 无证、过期、禁用、送检与停用都不能证明有效")
    void certificate() {
        assertTrue(valid(true, "QUALIFIED", "QUALIFIED", today.minusDays(1), today, today));
        assertFalse(valid(false, "QUALIFIED", "QUALIFIED", today, today, today));
        assertFalse(valid(true, "QUALIFIED", "PROHIBITED", today, today, today));
        assertFalse(valid(true, "QUALIFIED", "QUALIFIED", null, null, today));
        assertFalse(valid(true, "QUALIFIED", "QUALIFIED", today, today, today.plusDays(1)));
        assertFalse(valid(true, "QUALIFIED", "QUALIFIED", today, today, today.minusDays(1)));
    }

    @Test
    @DisplayName("AC-SPEC-014 同一登记多项检验只导出一个监管身份")
    void ledger() {
        UUID id = UUID.randomUUID();
        assertEquals(List.of(id), ledgerIds(List.of(id, id)));
    }
}

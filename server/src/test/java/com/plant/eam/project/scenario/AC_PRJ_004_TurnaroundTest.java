package com.plant.eam.project.scenario;

import static org.junit.jupiter.api.Assertions.*;

import com.plant.eam.project.api.Turnaround.*;
import com.plant.eam.project.domain.Overhaul;
import com.plant.eam.specialty.api.ProfessionalEvidenceApi.Conclusion;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_PRJ_004_TurnaroundTest {
    final UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
    final List<TaskPlan> tasks = List.of(task(a, "泵", 3), task(b, "泵", 1), task(c, "阀", 1));

    TaskPlan task(UUID id, String group, int days) {
        return new TaskPlan(id, id, group, days, a, BigDecimal.ONE);
    }

    final List<Dependency> edges =
            List.of(new Dependency(a, b, "FS", 1), new Dependency(a, c, "SS", 1));

    @Test
    @DisplayName("AC-PRJ-004 冻结三十项的分母不随两次批准追加而变")
    void scope() {
        assertEquals(new BigDecimal("6.67"), Overhaul.changeRate(30, 2));
        assertNull(Overhaul.changeRate(0, 0));
        assertFalse(Overhaul.generatable(true, "PENDING_APPROVAL"));
        assertFalse(Overhaul.generatable(false, "INCLUDED"));
        assertTrue(Overhaul.generatable(true, "INCLUDED"));
    }

    @Test
    @DisplayName("AC-PRJ-005 双关系含延迟的关键路径及环路")
    void path() {
        var rows = Overhaul.plan(tasks, edges);
        assertEquals(4, rows.get(b).earliest());
        assertEquals(0, rows.get(a).slack());
        assertEquals(0, rows.get(b).slack());
        assertEquals(3, rows.get(c).slack());
        var cycle = new ArrayList<>(edges);
        cycle.add(new Dependency(b, a, "SS", 0));
        assertThrows(IllegalArgumentException.class, () -> Overhaul.plan(tasks, cycle));
    }

    @Test
    @DisplayName("AC-PRJ-006 按天加权并保留分组和计划偏差")
    void progress() {
        var values = Overhaul.progress(tasks, edges, Map.of(a, 50, b, 0, c, 100), 2);
        assertEquals(50.0, values.total().actual(), 0.01);
        assertEquals(37.5, values.groups().get("泵").actual(), 0.01);
        assertEquals(-10.0, values.total().deviation(), 0.01);
    }

    @Test
    @DisplayName("AC-PRJ-007 复位确认与状态分开")
    void reset() {
        assertFalse(Overhaul.reset("REMOVED", null));
        assertFalse(Overhaul.reset("INSTALLED", a));
        assertTrue(Overhaul.reset("RETAINED", a));
    }

    @Test
    @DisplayName("AC-PRJ-008 开车前整改、检查记录与开车后遗留分开")
    void findings() {
        var issue = new Finding();
        issue.before = true;
        assertFalse(Overhaul.cleared(List.of(issue)));
        issue.before = false;
        assertTrue(Overhaul.cleared(List.of(issue)));
        assertFalse(
                Overhaul.qualified(
                        new Conclusion(
                                a,
                                1,
                                b,
                                c,
                                b,
                                "NDT",
                                "A",
                                "RECTIFY",
                                "FAIL",
                                OffsetDateTime.parse("2026-01-02T08:00:00+08:00"),
                                b,
                                "原件",
                                null,
                                null,
                                null,
                                1,
                                0,
                                true)));
    }

    @Test
    @DisplayName("AC-PRJ-009 必交资料缺一不可且不能以同类重复抵数")
    void documents() {
        assertFalse(Overhaul.complete(List.of("图纸", "说明"), List.of("图纸", "图纸")));
        assertTrue(Overhaul.complete(List.of("图纸", "说明"), List.of("说明", "图纸")));
    }

    @Test
    @DisplayName("AC-PRJ-015 总结仅计已验收的不同分项")
    void summary() {
        assertEquals(2, Overhaul.completed(List.of(a, a, b)));
    }

    @Test
    @DisplayName("AC-PRJ-008 整改工单不可借用原分项或别的问题的完工结果")
    void separateOrders() {
        var v = new Finding();
        v.id = a;
        v.order = b;
        assertFalse(Overhaul.correctiveProof(v, c, true, null));
        assertFalse(Overhaul.correctiveProof(v, b, false, null));
        assertFalse(Overhaul.correctiveProof(v, b, true, a));
        assertTrue(Overhaul.correctiveProof(v, b, true, null));
    }
}

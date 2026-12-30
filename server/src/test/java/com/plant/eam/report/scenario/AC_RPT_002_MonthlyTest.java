package com.plant.eam.report.scenario;

import static org.junit.jupiter.api.Assertions.*;

import com.plant.eam.report.api.TrialApi.Fact;
import com.plant.eam.report.domain.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_RPT_002_MonthlyTest {

    @Test
    @DisplayName("AC-RPT-002 发布版正文与当前明细隔离，迟传换版需重新审核")
    void frozen() {
        var original = Map.of("工单", "版本 1");
        var frozen = ReviewPolicy.digest(original);
        assertEquals(frozen, ReviewPolicy.digest(Map.of("工单", "版本 1")));
        assertNotEquals(frozen, ReviewPolicy.digest(Map.of("工单", "版本 2")));
        assertNotEquals(frozen, ReviewPolicy.digest(Map.of("工单", "版本 1", "迟传", "版本 1")));
        assertFalse(ReviewPolicy.publishable("PENDING_REVIEW", true, true));
        assertFalse(ReviewPolicy.publishable("APPROVED", false, true));
        assertFalse(ReviewPolicy.publishable("APPROVED", true, false));
        assertTrue(ReviewPolicy.publishable("APPROVED", true, true));
    }

    @Test
    @DisplayName("AC-RPT-009 空补录与非空期间都必须按送审版本锁定")
    void emptyPeriod() {
        var id = UUID.randomUUID();
        assertTrue(ReviewPolicy.sameFills(Map.of(), Map.of()));
        assertFalse(ReviewPolicy.sameFills(Map.of(), Map.of(id, 1)));
        assertFalse(ReviewPolicy.sameFills(Map.of(id, 2), Map.of(id, 1)));
        assertFalse(ReviewPolicy.writable(true, List.of()));
        assertTrue(ReviewPolicy.writable(false, List.of()));
    }

    @Test
    @DisplayName("AC-RPT-008 不沿用别年目标，缺数时不判未达标")
    void target() {
        var t = new ReviewPolicy.Target(2026, "HIGHER", BigDecimal.valueOf(95), 1);
        assertEquals(true, t.missed(2026, BigDecimal.valueOf(94)));
        assertEquals(false, t.missed(2026, BigDecimal.valueOf(95)));
        assertNull(t.missed(2025, BigDecimal.TEN));
        assertNull(t.missed(2026, null));
    }

    @Test
    @DisplayName("AC-RPT-005 按装置聚合可检索的数值属性并导出")
    void aggregate() throws Exception {
        var q = new Pivot("EQUIPMENT", "unit", "attr:power", "SUM", null, null, null, "TABLE");
        var result =
                q.run(
                        List.of(
                                Map.of("unit", "装置一", "attr:power", "3.5", "source", "a"),
                                Map.of("unit", "装置一", "attr:power", "4", "source", "b")),
                        Set.of("attr:power"));
        assertEquals(new BigDecimal("7.5"), result.getFirst().value());
        try (var book =
                new org.apache.poi.xssf.usermodel.XSSFWorkbook(
                        new java.io.ByteArrayInputStream(Pivot.excel(result)))) {
            assertEquals("装置一", book.getSheetAt(0).getRow(1).getCell(0).getStringCellValue());
        }
    }

    @Test
    @DisplayName("AC-RPT-006 拒绝任意文本、敏感字段和未登记参数")
    void reject() {
        for (String field : List.of("phone", "identityNo", "attr:private", "unit; select 1")) {
            assertThrows(
                    RuntimeException.class,
                    () ->
                            new Pivot(
                                            "EQUIPMENT",
                                            field,
                                            "amount",
                                            "SUM",
                                            null,
                                            null,
                                            null,
                                            "TABLE")
                                    .run(List.of(), Set.of()));
        }
    }

    @Test
    @DisplayName("AC-RPT-007 大修模式必须选择工程，不允许估算票数")
    void turnaround() {
        assertEquals("NORMAL", ReviewPolicy.mode(null));
        assertEquals("TURNAROUND", ReviewPolicy.mode(UUID.randomUUID()));
        assertFalse(ReviewPolicy.approved("PERMIT_COUNT"));
    }

    @Test
    @DisplayName("AC-RPT-007 已有大修项目和工单仍不能推算有效主证与专项票")
    void projectWithoutPermitOriginals() {
        var owner = UUID.randomUUID();
        var cutoff = OffsetDateTime.parse("2024-06-25T12:00:00+08:00");
        var project =
                new Fact(
                        "PROJECT",
                        UUID.randomUUID(),
                        null,
                        owner,
                        null,
                        "M",
                        "PROD",
                        "RUNNING",
                        null,
                        BigDecimal.ONE,
                        cutoff,
                        cutoff,
                        "虚构大修",
                        null);
        var order =
                new Fact(
                        "WO",
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        owner,
                        null,
                        "M",
                        "PROD",
                        "CLOSED",
                        "FAULT",
                        BigDecimal.ONE,
                        cutoff,
                        cutoff,
                        "虚构工单",
                        project.id());
        var rows = List.of(project, order);
        var base =
                new com.plant.eam.report.api.TrialApi.Calculation(
                        "fixture",
                        LocalDate.of(2024, 6, 1),
                        cutoff,
                        Trial.compute(rows),
                        Map.of(project.key(), project, order.key(), order),
                        List.of(),
                        List.of(),
                        false);
        var metrics = ReportBook.complete(base, rows, Map.of(), Set.of());
        var projects =
                metrics.stream()
                        .filter(m -> m.code().equals("PROJECT_COUNT"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(0, BigDecimal.ONE.compareTo(projects.value()));
        for (String code : List.of("PERMIT_COUNT", "PERMIT_MAIN", "PERMIT_SPECIAL")) {
            var items = metrics.stream().filter(m -> m.code().equals(code)).toList();
            assertEquals(1, items.size());
            var item = items.getFirst();
            assertNull(item.value());
            assertNull(item.numerator());
            assertNull(item.denominator());
            assertTrue(item.contributions().isEmpty());
            assertFalse(ReviewPolicy.approved(code));
        }
    }

    @Test
    @DisplayName("AC-RPT-003 跨组织比例按汇总分子分母，技术重放不重复计入")
    void rates() {
        var sample = new ArrayList<Fact>();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        for (int i = 0; i < 10; i++)
            sample.add(
                    new Fact(
                            "EQUIPMENT",
                            UUID.randomUUID(),
                            null,
                            i == 0 ? a : b,
                            null,
                            "M",
                            "PROD",
                            "RUNNING",
                            i < 8 ? "GOOD" : "BAD",
                            BigDecimal.ONE,
                            null,
                            null,
                            "虚构",
                            null));
        sample.add(sample.getFirst());
        var v = Trial.compute(sample).getFirst();
        assertEquals(10, v.contributions().size());
        assertEquals(0, BigDecimal.valueOf(80).compareTo(v.value()));
    }

    @Test
    @DisplayName("AC-RPT-003 按执行单位关联末轮凭据，退料按原计量单位冲减")
    void groupDetail() {
        UUID order = UUID.randomUUID(), last = UUID.randomUUID(), machine = UUID.randomUUID();
        var rows = new ArrayList<Fact>();
        rows.add(
                new Fact(
                        "CLOSED",
                        order,
                        machine,
                        null,
                        null,
                        null,
                        null,
                        "A",
                        "3",
                        BigDecimal.ONE,
                        null,
                        null,
                        "工单",
                        last));
        rows.add(
                new Fact(
                        "COST",
                        last,
                        machine,
                        null,
                        null,
                        null,
                        null,
                        "CLOSED",
                        "2",
                        BigDecimal.TEN,
                        null,
                        null,
                        "工单",
                        order));
        rows.add(
                new Fact(
                        "COST",
                        UUID.randomUUID(),
                        machine,
                        null,
                        null,
                        null,
                        null,
                        "CLOSED",
                        "1",
                        BigDecimal.ONE,
                        null,
                        null,
                        "工单",
                        order));
        for (int qty : List.of(5, -2))
            rows.add(
                    new Fact(
                            "USAGE",
                            UUID.randomUUID(),
                            machine,
                            null,
                            null,
                            null,
                            null,
                            "P",
                            "轴套 · 件",
                            BigDecimal.valueOf(qty),
                            null,
                            null,
                            "工单",
                            order));
        rows.add(rows.getLast());
        var metrics = ReportBook.details(rows);
        assertEquals(
                0,
                BigDecimal.TEN.compareTo(
                        metrics.stream()
                                .filter(m -> m.code().equals("MAINT_COST/A"))
                                .findFirst()
                                .orElseThrow()
                                .value()));
        assertEquals(
                0,
                BigDecimal.valueOf(3)
                        .compareTo(
                                metrics.stream()
                                        .filter(m -> m.code().startsWith("NET_USAGE/"))
                                        .findFirst()
                                        .orElseThrow()
                                        .value()));
        assertNull(
                metrics.stream()
                        .filter(m -> m.code().equals("EXEC_HOURS/A"))
                        .findFirst()
                        .orElseThrow()
                        .value());
    }

    @Test
    @DisplayName("AC-RPT-008 装置、专业和执行单位维度分开，未设置时不使用其他维度目标")
    void separateTargets() {
        var unit = UUID.randomUUID();
        assertNotEquals(
                ReviewPolicy.dimension(unit, null, null), ReviewPolicy.dimension(null, null, unit));
        assertNotEquals(
                ReviewPolicy.dimension(unit, null, null), ReviewPolicy.dimension(unit, "M", null));
        assertEquals("", ReviewPolicy.dimension(null, null, null));
    }

    @Test
    @DisplayName("AC-RPT-004 跨单位补录合并原始分子分母，重复贡献和零分母不产生虚假结果")
    void weightedFills() {
        var contributions =
                List.of(
                        new com.plant.eam.report.api.TrialApi.Contribution(
                                "A", BigDecimal.ONE, BigDecimal.ONE, "甲"),
                        new com.plant.eam.report.api.TrialApi.Contribution(
                                "B", BigDecimal.valueOf(2), BigDecimal.valueOf(9), "乙"));
        var total = ReportBook.instrument("INST_USAGE_RATE", contributions);
        assertEquals(0, BigDecimal.valueOf(30).compareTo(total.value()));
        assertEquals(2, total.contributions().size());
        assertNull(
                ReportBook.instrument(
                                "INST_CONTROL_RATE",
                                List.of(
                                        new com.plant.eam.report.api.TrialApi.Contribution(
                                                "空", BigDecimal.ZERO, BigDecimal.ZERO, "空")))
                        .value());
        assertEquals(
                BigDecimal.ONE,
                ReportBook.instrument(
                                "INST_USAGE_RATE",
                                List.of(contributions.getFirst(), contributions.getFirst()))
                        .numerator());
    }

    @Test
    @DisplayName("AC-RPT-003 电气复查不增加应试期次，延期 LDAR 不按已修复记")
    void periods() {
        var a =
                new Fact(
                        "ELEC",
                        UUID.randomUUID(),
                        null,
                        null,
                        null,
                        null,
                        null,
                        "PASS",
                        null,
                        BigDecimal.ONE,
                        null,
                        null,
                        "原期次",
                        null);
        var b =
                new Fact(
                        "LDAR_REPAIR",
                        UUID.randomUUID(),
                        null,
                        null,
                        null,
                        null,
                        null,
                        "DELAYED",
                        null,
                        null,
                        null,
                        null,
                        "延期",
                        null);
        var computed = Trial.compute(List.of(a, a, b));
        assertEquals(
                0,
                BigDecimal.valueOf(100)
                        .compareTo(
                                computed.stream()
                                        .filter(m -> m.code().equals("ELEC_TEST_ON_TIME_RATE"))
                                        .findFirst()
                                        .orElseThrow()
                                        .value()));
        assertNull(
                computed.stream()
                        .filter(m -> m.code().equals("LDAR_REPAIR_ON_TIME_RATE"))
                        .findFirst()
                        .orElseThrow()
                        .value());
    }

    @Test
    @DisplayName("AC-RPT-002 试算隔离不同身份和范围，冻结键只绑定原始月报")
    void valueKeys() {
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        assertNotEquals(
                ReviewPolicy.calculationKey(a, b, "M", "D"),
                ReviewPolicy.calculationKey(b, a, "M", "D"));
        assertNotEquals(
                ReviewPolicy.calculationKey(a, b, "M", "D"),
                ReviewPolicy.calculationKey(a, b, "N", "D"));
        assertNotEquals(a.toString(), ReviewPolicy.calculationKey(a, b, "M", "D"));
    }
}

package com.plant.eam.report.domain;

import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import java.io.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** B13 自助查询只作用于已经过范围过滤的白名单投影。 */
@io.swagger.v3.oas.annotations.media.Schema(name = "ReportPivot")
public record Pivot(
        String dataset,
        String group,
        String field,
        String aggregate,
        String filter,
        String operator,
        String expected,
        String chart) {
    private static final int FILTER_TEXT_LENGTH = 150;
    private static final int MAX_EXPORT_ROWS = 200000;

    @com.fasterxml.jackson.annotation.JsonAnySetter
    public void unsupported(String field, Object value) {
        throw new IllegalArgumentException("请求包含未经登记的字段");
    }

    public static final Set<String> DATA =
            Set.of(
                    "EQUIPMENT",
                    "WO",
                    "COMPLIANCE",
                    "OBSERVATION",
                    "ANOMALY",
                    "HAZARD",
                    "PM_RECORD",
                    "USAGE",
                    "COST",
                    "COST_LINE",
                    "ENTRY",
                    "MATERIAL",
                    "LDAR",
                    "TML",
                    "INTERLOCK",
                    "ELEC",
                    "CLOSED",
                    "LABOR",
                    "SCORE",
                    "INSP_TASK",
                    "PM_DUE",
                    "PM_ITEM");
    public static final Set<String> BASE =
            Set.of(
                    "equipment",
                    "unit",
                    "owner",
                    "specialty",
                    "domain",
                    "state",
                    "detail",
                    "amount",
                    "reference",
                    "day",
                    "class",
                    "criticality");

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportBucket")
    public record Bucket(
            String label, BigDecimal value, int rows, int missing, List<String> sources) {}

    private static void check(boolean valid) {
        if (!valid) throw new BizException(CommonErrors.BAD_REQUEST);
    }

    public List<Bucket> run(List<Map<String, String>> rows, Set<String> attrs) {
        var fields = new HashSet<>(BASE);
        if ("EQUIPMENT".equals(dataset)) fields.addAll(attrs);
        check(
                dataset != null
                        && DATA.contains(dataset)
                        && fields.contains(group)
                        && fields.contains(field)
                        && aggregate != null
                        && Set.of("SUM", "AVG", "MIN", "MAX", "COUNT").contains(aggregate)
                        && ("COUNT".equals(aggregate)
                                || "amount".equals(field)
                                || attrs.contains(field))
                        && chart != null
                        && Set.of("TABLE", "BAR", "LINE", "PIE").contains(chart));
        if (filter != null)
            check(
                    fields.contains(filter)
                            && operator != null
                            && Set.of("eq", "ne", "gt", "lt", "ge", "le").contains(operator)
                            && expected != null
                            && expected.length() <= FILTER_TEXT_LENGTH
                            && expected.matches("[\\p{L}0-9_. /+-]+")
                            && !expected.matches(
                                    "(?i).*\\b(select|from|drop|insert|delete|update|union|alter|exec)\\b.*"));
        else check(operator == null && expected == null);
        var grouped = new TreeMap<String, List<Map<String, String>>>();
        for (var row : rows) {
            if (filter != null && !match(row.get(filter))) continue;
            grouped.computeIfAbsent(row.getOrDefault(group, "未登记"), k -> new ArrayList<>())
                    .add(row);
        }
        var result = new ArrayList<Bucket>();
        grouped.forEach(
                (key, set) -> {
                    var values =
                            set.stream().map(r -> r.get(field)).filter(Objects::nonNull).toList();
                    BigDecimal value = null;
                    if (aggregate.equals("COUNT")) value = BigDecimal.valueOf(set.size());
                    else if (!values.isEmpty()) {
                        var nums = values.stream().map(BigDecimal::new).toList();
                        var sum = nums.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
                        value =
                                switch (aggregate) {
                                    case "SUM" -> sum;
                                    case "AVG" ->
                                            sum.divide(
                                                    BigDecimal.valueOf(nums.size()),
                                                    6,
                                                    RoundingMode.HALF_UP);
                                    case "MAX" -> Collections.max(nums);
                                    default -> Collections.min(nums);
                                };
                    }
                    result.add(
                            new Bucket(
                                    key,
                                    value,
                                    set.size(),
                                    set.size() - values.size(),
                                    set.stream().map(r -> r.get("source")).toList()));
                });
        return result;
    }

    private boolean match(String raw) {
        if (raw == null) return false;
        if ("eq".equals(operator)) return raw.equals(expected);
        if ("ne".equals(operator)) return !raw.equals(expected);
        try {
            int cmp = new BigDecimal(raw).compareTo(new BigDecimal(expected));
            return switch (operator) {
                case "gt" -> cmp > 0;
                case "lt" -> cmp < 0;
                case "ge" -> cmp >= 0;
                default -> cmp <= 0;
            };
        } catch (NumberFormatException e) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
    }

    public static byte[] excel(List<Bucket> rows) {
        check(rows.size() <= MAX_EXPORT_ROWS);
        try (var book = new XSSFWorkbook();
                var out = new ByteArrayOutputStream()) {
            var page = book.createSheet("分组汇总");
            var header = page.createRow(0);
            for (String title : List.of("分组", "结果", "条数", "缺项"))
                header.createCell(Math.max(0, header.getLastCellNum())).setCellValue(title);
            int i = 0;
            for (var group : rows) {
                var row = page.createRow(++i);
                row.createCell(0).setCellValue(group.label());
                if (group.value() != null)
                    row.createCell(1).setCellValue(group.value().doubleValue());
                row.createCell(2).setCellValue(group.rows());
                row.createCell(3).setCellValue(group.missing());
            }
            book.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("无法生成报表", e);
        }
    }
}

package com.plant.eam.report.domain;

import com.plant.eam.report.api.TrialApi.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;
import java.util.function.Function;

public final class ReportBook {
    private ReportBook() {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportSheet")
    public record Sheet(String code, String name, List<String> sources, List<String> indicators) {}

    public static final List<Sheet> SHEETS =
            List.of(
                    new Sheet(
                            "two-rate",
                            "两率",
                            List.of("EQUIPMENT", "SEAL", "LEAK", "MANUAL"),
                            List.of(
                                    "EQ_GOOD_RATE_NEW",
                                    "EQ_GOOD_RATE_OLD",
                                    "MAIN_GOOD_RATE",
                                    "LEAK_RATE_STATIC",
                                    "LEAK_RATE_DYNAMIC",
                                    "INST_USAGE_RATE",
                                    "INST_CONTROL_RATE")),
                    new Sheet(
                            "equipment",
                            "设备",
                            List.of("EQUIPMENT", "INSTALL"),
                            List.of("EQUIPMENT_COUNT", "EQ_GOOD_RATE_NEW")),
                    new Sheet(
                            "failure-analysis",
                            "故障分析",
                            List.of("FAILURE", "DOWNTIME", "WAIT", "RUNTIME", "REWORK", "SHUTDOWN"),
                            List.of(
                                    "FAILURE_COUNT",
                                    "FAILURE_DOWNTIME",
                                    "MTBF",
                                    "MTTR",
                                    "UNPLANNED_SHUTDOWN_COUNT",
                                    "REWORK_RATE",
                                    "EQ_AVAILABILITY")),
                    new Sheet(
                            "maint-cost",
                            "维修费用",
                            List.of("COST", "COST_LINE"),
                            List.of("MAINT_COST")),
                    new Sheet("pm", "预防维护", List.of("PM_DUE"), List.of("PM_ON_TIME_RATE")),
                    new Sheet(
                            "plan",
                            "检维修计划",
                            List.of("PM_ITEM", "PM_DUE", "WO"),
                            List.of("PLAN_COMPLETION_RATE", "PLANNED_MAINT_RATIO")),
                    new Sheet(
                            "exec-unit-perf",
                            "执行单位绩效",
                            List.of(
                                    "CLOSED",
                                    "SCORE",
                                    "LABOR",
                                    "TIMELY_RESPONSE",
                                    "TIMELY_FINISH",
                                    "CLOSED_REWORK",
                                    "COST",
                                    "COST_LINE",
                                    "USAGE"),
                            List.of(
                                    "EXEC_COMPLETED",
                                    "EXEC_RESPONSE",
                                    "EXEC_FINISH",
                                    "EXEC_REWORK",
                                    "EXEC_RATING",
                                    "EXEC_HOURS",
                                    "MAINT_COST")),
                    new Sheet(
                            "specialty",
                            "专业管理",
                            List.of(
                                    "COMPLIANCE",
                                    "INTERLOCK",
                                    "TML",
                                    "LDAR",
                                    "LDAR_REPAIR",
                                    "ELEC",
                                    "MANUAL"),
                            List.of(
                                    "SE_ON_TIME_RATE",
                                    "SV_ON_TIME_RATE",
                                    "METER_ON_TIME_RATE",
                                    "ELEC_TEST_ON_TIME_RATE",
                                    "INTERLOCK_IN_SERVICE_RATE",
                                    "INST_GOOD_RATE",
                                    "INST_USAGE_RATE",
                                    "INST_CONTROL_RATE",
                                    "BYPASS_COUNT",
                                    "BYPASS_AVG_HOURS",
                                    "BYPASS_OVERDUE_COUNT",
                                    "TML_ALERT_COUNT",
                                    "LDAR_LEAK_RATE",
                                    "LDAR_REPAIR_ON_TIME_RATE")),
                    new Sheet(
                            "spare-usage",
                            "备件使用",
                            List.of("PART", "RETURN", "USAGE"),
                            List.of("PART_LINES")),
                    new Sheet("runtime", "运行", List.of("RUNTIME", "RUN"), List.of("RUNTIME_HOURS")),
                    new Sheet("lube", "润滑", List.of("PM_RECORD"), List.of("LUBE_COUNT")),
                    new Sheet(
                            "workshop",
                            "车间设备",
                            List.of("EQUIPMENT", "LEAK", "SEAL"),
                            List.of("EQ_GOOD_RATE_NEW", "LEAK_RATE_STATIC", "LEAK_RATE_DYNAMIC")),
                    new Sheet(
                            "inspection",
                            "巡检执行",
                            List.of("OBSERVATION", "INSP_TASK", "ASSESSMENT"),
                            List.of("INSP_COMPLETION_RATE", "INSP_MISS_RATE")),
                    new Sheet(
                            "anomaly",
                            "异常",
                            List.of("ANOMALY", "HAZARD"),
                            List.of("ANOMALIES", "HAZARD_COUNT")),
                    new Sheet(
                            "orders",
                            "工单",
                            List.of("WO", "WO_ACTION", "RESPONSE", "FINISH", "WAIT"),
                            List.of(
                                    "WO_COUNT",
                                    "WO_RESPONSE_ON_TIME_RATE",
                                    "WO_FINISH_ON_TIME_RATE")),
                    new Sheet("due", "到期清单", List.of("COMPLIANCE", "PM_DUE", "ELEC"), List.of()),
                    new Sheet(
                            "hazard",
                            "隐患",
                            List.of("HAZARD", "HAZARD_DUE"),
                            List.of(
                                    "HAZARD_COUNT",
                                    "HAZARD_RECTIFY_RATE",
                                    "HAZARD_ON_TIME_RATE",
                                    "HAZARD_OVERDUE_COUNT")),
                    new Sheet(
                            "permit",
                            "作业许可",
                            List.of(),
                            List.of("PERMIT_COUNT", "PERMIT_MAIN", "PERMIT_SPECIAL")),
                    new Sheet(
                            "contractor",
                            "承包商",
                            List.of("ENTRY", "PRESENCE", "VIOLATION"),
                            List.of("CONTRACTOR_ONSITE", "VIOLATION_COUNT")),
                    new Sheet("risk", "风险", List.of("RISK", "RISK_CHECK"), List.of("RISK_COUNT")),
                    new Sheet(
                            "entry",
                            "入厂人次",
                            List.of("ENTRY", "PRESENCE", "VISITOR"),
                            List.of("ENTRY_COUNT", "VISITORS", "CONTRACTOR_ONSITE")),
                    new Sheet(
                            "material",
                            "物资进出",
                            List.of("MATERIAL", "INBOUND", "OUTBOUND", "RETURNED"),
                            List.of("MATERIAL_LINES")),
                    new Sheet(
                            "external-repair",
                            "外修在外",
                            List.of("EXTERNAL_REPAIR"),
                            List.of("EXTERNAL_LINES")),
                    new Sheet("project", "工程", List.of("PROJECT"), List.of("PROJECT_COUNT")),
                    new Sheet("act", "评选", List.of(), List.of("ACT_POINTS")));
    public static final Map<String, String> PENDING =
            Map.ofEntries(
                    Map.entry("INST_GOOD_RATE", "仪表完好率"),
                    Map.entry("INST_USAGE_RATE", "仪表使用率"),
                    Map.entry("INST_CONTROL_RATE", "仪表控制率"),
                    Map.entry("EQ_AVAILABILITY", "设备可用率"),
                    Map.entry("INTERLOCK_IN_SERVICE_RATE", "联锁投用率"),
                    Map.entry("BYPASS_COUNT", "联锁摘除次数"),
                    Map.entry("BYPASS_AVG_HOURS", "平均摘除时长"),
                    Map.entry("BYPASS_OVERDUE_COUNT", "超时未恢复"),
                    Map.entry("ELEC_TEST_ON_TIME_RATE", "电气预防试验按期率"),
                    Map.entry("LDAR_REPAIR_ON_TIME_RATE", "LDAR 修复及时率"),
                    Map.entry("HAZARD_RECTIFY_RATE", "隐患整改率"),
                    Map.entry("HAZARD_ON_TIME_RATE", "隐患按期整改率"),
                    Map.entry("HAZARD_OVERDUE_COUNT", "逾期未整改"),
                    Map.entry("PERMIT_COUNT", "作业许可"),
                    Map.entry("PERMIT_MAIN", "有效主证"),
                    Map.entry("PERMIT_SPECIAL", "有效专项票"),
                    Map.entry("VIOLATION_COUNT", "违章次数"),
                    Map.entry("RISK_COUNT", "风险措施"),
                    Map.entry("ACT_POINTS", "评选积分"));

    public static Metric sum(
            String code,
            String name,
            String unit,
            List<Fact> rows,
            Function<Fact, BigDecimal> value) {
        var lines =
                rows.stream()
                        .map(f -> new Contribution(f.key(), value.apply(f), BigDecimal.ZERO, "按原件"))
                        .toList();
        BigDecimal result =
                lines.isEmpty() || lines.stream().anyMatch(c -> c.numerator() == null)
                        ? null
                        : lines.stream()
                                .map(Contribution::numerator)
                                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Metric(
                code,
                name,
                "有权原件汇总",
                unit,
                result,
                BigDecimal.ONE,
                result,
                result == null ? "缺少完整依据" : "",
                lines);
    }

    public static Metric missing(String code, String name) {
        return new Metric(code, name, "原件或口径待核", "", null, null, null, "无可核实依据，不计为零", List.of());
    }

    public static List<Metric> complete(
            Calculation base, List<Fact> rows, Map<UUID, String> levels, Set<String> main) {
        var all = new ArrayList<>(base.metrics());
        var groups = rows.stream().collect(java.util.stream.Collectors.groupingBy(Fact::kind));
        var selected =
                groups.getOrDefault("EQUIPMENT", List.of()).stream()
                        .filter(
                                f ->
                                        levels.get(f.id()) != null
                                                && main.contains(levels.get(f.id())))
                        .toList();
        var m = Trial.compute(selected).getFirst();
        all.add(
                new Metric(
                        "MAIN_GOOD_RATE",
                        "主要设备完好率",
                        m.formula(),
                        m.unit(),
                        m.numerator(),
                        m.denominator(),
                        m.value(),
                        m.note(),
                        m.contributions()));
        all.add(
                sum(
                        "RUNTIME_HOURS",
                        "运行小时",
                        "h",
                        groups.getOrDefault("RUNTIME", List.of()),
                        f -> "VALID".equals(f.state()) ? f.amount() : null));
        all.add(
                sum(
                        "LUBE_COUNT",
                        "润滑记录",
                        "条",
                        groups.getOrDefault("PM_RECORD", List.of()),
                        f -> BigDecimal.ONE));
        all.add(
                sum(
                        "MATERIAL_LINES",
                        "物资明细",
                        "行",
                        groups.getOrDefault("MATERIAL", List.of()),
                        f -> BigDecimal.ONE));
        all.add(
                sum(
                        "EXTERNAL_LINES",
                        "外修在外明细",
                        "行",
                        groups.getOrDefault("EXTERNAL_REPAIR", List.of()),
                        f -> BigDecimal.ONE));
        all.add(
                sum(
                        "RISK_COUNT",
                        "风险措施",
                        "条",
                        groups.getOrDefault("RISK", List.of()),
                        f -> BigDecimal.ONE));
        all.add(
                sum(
                        "PROJECT_COUNT",
                        "项目数",
                        "项",
                        groups.getOrDefault("PROJECT", List.of()),
                        f -> BigDecimal.ONE));
        all.add(
                sum(
                        "ENTRY_COUNT",
                        "入厂人次",
                        "人次",
                        groups.getOrDefault("ENTRY", List.of()),
                        f -> f.amount()));
        all.add(
                sum(
                        "VISITORS",
                        "入厂去重人数",
                        "人",
                        groups.getOrDefault("VISITOR", List.of()),
                        Fact::amount));
        all.add(
                sum(
                        "CONTRACTOR_ONSITE",
                        "当前在场",
                        "人",
                        groups.getOrDefault("PRESENCE", List.of()),
                        Fact::amount));
        new TreeMap<>(PENDING)
                .forEach(
                        (k, n) -> {
                            if (all.stream().noneMatch(v -> v.code().equals(k)))
                                all.add(missing(k, n));
                        });
        return List.copyOf(all);
    }

    /** 19 执行单位与实耗明细。每个工单只取已关联的末轮核定额，领退净额不跨实物、物料或单位。 */
    public static List<Metric> details(Collection<Fact> facts) {
        var result = new ArrayList<Metric>();
        var byKey = new TreeMap<String, Fact>();
        for (var f : facts) byKey.putIfAbsent(f.key(), f);
        var units = new TreeMap<String, List<Fact>>();
        var usage = new TreeMap<String, List<Fact>>();
        for (var f : byKey.values()) {
            if ("CLOSED".equals(f.kind()) && f.state() != null) {
                var group = units.computeIfAbsent(f.state(), k -> new ArrayList<>());
                group.add(f);
                for (String kind :
                        List.of(
                                "TIMELY_RESPONSE",
                                "TIMELY_FINISH",
                                "CLOSED_REWORK",
                                "SCORE",
                                "LABOR")) {
                    var line = byKey.get(kind + "/" + f.id());
                    if (line != null
                            && f.state().equals(line.state())
                            && Objects.equals(f.parent(), line.parent())) group.add(line);
                }
                var cost = byKey.get("COST/" + f.parent());
                if (cost != null && f.id().equals(cost.parent())) group.add(cost);
            }
            if ("USAGE".equals(f.kind())
                    && f.equipment() != null
                    && f.state() != null
                    && f.detail() != null)
                usage.computeIfAbsent(
                                f.equipment() + "/" + f.state() + "/" + f.detail(),
                                k -> new ArrayList<>())
                        .add(f);
        }
        units.forEach(
                (org, group) -> {
                    long orders = group.stream().filter(f -> "CLOSED".equals(f.kind())).count();
                    for (var m : Trial.compute(group)) {
                        if (!m.code().startsWith("EXEC_") && !"MAINT_COST".equals(m.code()))
                            continue;
                        boolean incomplete = m.contributions().size() != orders;
                        result.add(
                                new Metric(
                                        m.code() + "/" + org,
                                        m.name() + " · " + org,
                                        m.formula(),
                                        m.unit(),
                                        incomplete ? null : m.numerator(),
                                        incomplete ? null : m.denominator(),
                                        incomplete ? null : m.value(),
                                        incomplete ? "缺少结案单对应原件" : m.note(),
                                        m.contributions()));
                    }
                });
        usage.forEach(
                (key, group) -> {
                    var f = group.getFirst();
                    var unit = f.detail().lastIndexOf(" · ");
                    result.add(
                            sum(
                                    "NET_USAGE/" + key,
                                    "净用量 · " + f.detail() + " · " + f.equipment(),
                                    unit < 0 ? "" : f.detail().substring(unit + 3),
                                    group,
                                    Fact::amount));
                });
        return List.copyOf(result);
    }

    public static Metric instrument(String code, List<Contribution> source) {
        var bySource = new TreeMap<String, Contribution>();
        source.forEach(c -> bySource.putIfAbsent(c.source(), c));
        var lines = List.copyOf(bySource.values());
        var top =
                lines.stream()
                        .map(Contribution::numerator)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
        var bottom =
                lines.stream()
                        .map(Contribution::denominator)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean absent = lines.isEmpty();
        var value =
                bottom.signum() == 0
                        ? null
                        : top.multiply(BigDecimal.valueOf(100))
                                .divide(bottom, 6, RoundingMode.HALF_UP);
        return new Metric(
                code,
                "INST_USAGE_RATE".equals(code) ? "仪表使用率" : "仪表控制率",
                "有权补录分子合计 / 分母合计",
                "%",
                absent ? null : top,
                absent ? null : bottom,
                value,
                absent ? "无可读补录" : value == null ? "分母为零" : "人工补录",
                lines);
    }
}

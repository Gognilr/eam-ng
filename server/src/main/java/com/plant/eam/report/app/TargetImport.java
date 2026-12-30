package com.plant.eam.report.app;

import com.plant.eam.common.imports.*;
import com.plant.eam.report.app.ReportDesk.TargetEdit;
import com.plant.eam.report.domain.ReportBook;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class TargetImport implements ImportDef {
    private final ReportDesk desk;
    private final TrialService trial;

    TargetImport(ReportDesk desk, TrialService trial) {
        this.desk = desk;
        this.trial = trial;
    }

    public String code() {
        return "REPORT_TARGET";
    }

    public String name() {
        return "年度指标目标";
    }

    public List<ImportParam> params() {
        return List.of();
    }

    public List<String> uniqueKey() {
        return List.of("year", "code");
    }

    public List<String> dependsOn() {
        return List.of();
    }

    public List<String> requiredPermissions() {
        return List.of("report:target:edit");
    }

    public List<ImportColumn> columns(Map<String, Object> params) {
        return List.of(
                new ImportColumn("year", "年度", ImportValueType.INTEGER, true, null, null, "生效年度"),
                new ImportColumn("code", "指标编码", ImportValueType.CODE, true, null, null, "报表指标编码"),
                new ImportColumn(
                        "direction",
                        "方向",
                        ImportValueType.CODE,
                        true,
                        null,
                        null,
                        "HIGHER 或 LOWER"),
                new ImportColumn(
                        "value", "目标", ImportValueType.DECIMAL, true, null, null, "按指标显示单位填报"),
                new ImportColumn(
                        "version", "当前版本", ImportValueType.INTEGER, true, null, null, "首次填写为 0"));
    }

    private TargetEdit parse(ImportRow r) {
        var v = r.values();
        return new TargetEdit(
                v.get("code").toString(),
                new BigDecimal(v.get("year").toString()).intValueExact(),
                v.get("direction").toString(),
                new BigDecimal(v.get("value").toString()),
                new BigDecimal(v.get("version").toString()).intValueExact(),
                null,
                null);
    }

    public RowResult validate(ImportRow row, ImportContext ctx) {
        if (!trial.actor("target:edit").equals(ctx.operatorId())) throw ReportDesk.missing();
        TargetEdit t;
        try {
            t = parse(row);
        } catch (ArithmeticException | IllegalArgumentException | NullPointerException e) {
            return new RowResult(List.of(new ImportFieldError("value", "请核对年度、目标和版本")));
        }
        var current = desk.targets(t.year()).get(t.code());
        boolean ok =
                t.year() > 0
                        && t.version() == (current == null ? 0 : current.version())
                        && t.value().signum() >= 0
                        && Set.of("HIGHER", "LOWER").contains(t.direction())
                        && ReportBook.SHEETS.stream()
                                .anyMatch(s -> s.indicators().contains(t.code()));
        return ok
                ? new RowResult(List.of(), current == null ? "CREATED" : "UPDATED", t.toString())
                : new RowResult(List.of(new ImportFieldError("code", "指标、方向、目标或版本不符")));
    }

    public UpsertResult upsert(ImportRow row, ImportContext ctx) {
        var t = parse(row);
        if (!trial.actor("target:edit").equals(ctx.operatorId())) throw ReportDesk.missing();
        var saved = desk.target(t);
        return new UpsertResult(
                desk.targetId(t.code(), saved.year(), saved.version()),
                t.version() == 0,
                Map.of("version", saved.version()));
    }
}

package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;
import static com.plant.eam.pm.domain.MaintenanceRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.schedule.api.*;
import com.plant.eam.spare.api.SideAvailabilityApi;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class Demand {
    private static final int NOTE_COLUMN = 6;

    private final PmStore s;
    private final Plans plans;
    private final SideAvailabilityApi stock;
    private final Procedures procedures;

    public Demand(PmStore s, Plans plans, SideAvailabilityApi stock, Procedures procedures) {
        this.s = s;
        this.plans = plans;
        this.stock = stock;
        this.procedures = procedures;
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmSelection")
    public record Selection(UUID plan, List<UUID> backlog) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmLine")
    public record Line(
            String code,
            String name,
            String unit,
            BigDecimal quantity,
            String warehouse,
            List<SideAvailabilityApi.StockPosition> side,
            String shortage) {}

    public List<Line> compute(Selection selection) {
        var parts = new ArrayList<Part>();
        if (selection.plan() != null) {
            s.require("plan:view");
            var plan = s.get("PLAN", selection.plan(), false);
            for (var row : plans.lines(plan, false))
                parts.addAll(s.body(row, ScheduleLine.class).estimate().parts());
        } else {
            s.require("backlog:view");
            check(selection.backlog() != null && !selection.backlog().isEmpty());
            for (var id : new LinkedHashSet<>(selection.backlog())) {
                var row = s.get("BACKLOG", id, false);
                expect(row.is("PENDING"));
                parts.addAll(s.body(row, Backlog.class).work().parts());
            }
        }
        return combine(parts);
    }

    public byte[] projectSheet(UUID project, List<UUID> ids) throws java.io.IOException {
        s.require("backlog:view");
        var parts = new ArrayList<Part>();
        for (var id : new LinkedHashSet<>(ids)) {
            var row = s.get("BACKLOG", id, false);
            expect(project.equals(row.target()) && (row.is("PLANNED") || row.is("DONE")));
            parts.addAll(s.body(row, Backlog.class).work().parts());
        }
        return render(combine(parts));
    }

    private List<Line> combine(List<Part> parts) {
        var positions = stock.positions();
        return parts.stream()
                .collect(java.util.stream.Collectors.groupingBy(v -> List.of(v.code(), v.unit())))
                .values()
                .stream()
                .map(
                        values -> {
                            var item = values.getFirst();
                            var matches =
                                    positions.stream()
                                            .filter(
                                                    v ->
                                                            item.code().equals(v.code())
                                                                    && item.unit().equals(v.unit()))
                                            .toList();
                            return new Line(
                                    item.code(),
                                    item.name(),
                                    item.unit(),
                                    total(values.stream().map(Part::quantity).toList()),
                                    "待核",
                                    matches,
                                    shortageStatus());
                        })
                .sorted(Comparator.comparing(Line::code).thenComparing(Line::unit))
                .toList();
    }

    public byte[] sheet(Selection selection) throws java.io.IOException {
        return render(compute(selection));
    }

    private byte[] render(List<Line> lines) throws java.io.IOException {
        try (var book = new org.apache.poi.xssf.usermodel.XSSFWorkbook();
                var out = new java.io.ByteArrayOutputStream()) {
            var sheet = book.createSheet("检修需求");
            var header = sheet.createRow(0);
            int c = 0;
            for (var label : List.of("存货编码", "名称", "单位", "需求", "分仓参考数量与时间", "在途", "机旁库存与时间", "缺口"))
                header.createCell(c++).setCellValue(label);
            int i = 0;
            for (var line : lines) {
                var row = sheet.createRow(++i);
                row.createCell(0).setCellValue(line.code());
                row.createCell(1).setCellValue(line.name());
                row.createCell(2).setCellValue(line.unit());
                row.createCell(3).setCellValue(line.quantity().doubleValue());
                row.createCell(4).setCellValue(line.warehouse());
                row.createCell(5).setCellValue("待核");
                row.createCell(6)
                        .setCellValue(
                                line.side().isEmpty()
                                        ? "未匹配"
                                        : line.side().stream()
                                                .map(
                                                        v ->
                                                                v.storeName()
                                                                        + " "
                                                                        + v.quantity()
                                                                        + " @ "
                                                                        + v.changedAt())
                                                .collect(
                                                        java.util.stream.Collectors.joining(
                                                                " / ")));
                row.createCell(7).setCellValue(line.shortage());
            }
            for (int col = 0; col < c; col++)
                sheet.setColumnWidth(col, (col == NOTE_COLUMN ? 60 : 22) * 256);
            book.write(out);
            return out.toByteArray();
        }
    }

    public byte[] word(UUID id) throws java.io.IOException {
        var row = procedures.original(id);
        expect(row.is("PUBLISHED") || row.is("RETIRED"));
        var doc = s.body(row, Procedure.class);
        try (var book = new org.apache.poi.xwpf.usermodel.XWPFDocument();
                var out = new java.io.ByteArrayOutputStream()) {
            var head = book.createParagraph().createRun();
            head.setBold(true);
            head.setFontSize(18);
            head.setText(row.title());
            book.createParagraph()
                    .createRun()
                    .setText("版本 " + id + " · 生效 " + doc.effective() + " · " + doc.cycle());
            book.createParagraph().createRun().setText(Objects.toString(doc.scope(), ""));
            book.createParagraph()
                    .createRun()
                    .setText(
                            "适用类别 "
                                    + doc.work().level()
                                    + " · 作业票 "
                                    + String.join("、", doc.work().permits()));
            for (var step : doc.steps())
                book.createParagraph()
                        .createRun()
                        .setText(
                                step.section()
                                        + "　"
                                        + step.text()
                                        + "　"
                                        + (step.measured()
                                                ? "实测 "
                                                        + Objects.toString(step.lower(), "—")
                                                        + " 至 "
                                                        + Objects.toString(step.upper(), "—")
                                                        + "　"
                                                : "")
                                        + Objects.toString(step.standard(), "")
                                        + " "
                                        + Objects.toString(step.control(), "")
                                        + (step.acceptance() ? "　验收" : ""));
            book.createParagraph().createRun().setText("工时 " + doc.work().hours());
            for (var part : doc.work().parts())
                book.createParagraph()
                        .createRun()
                        .setText(
                                part.code()
                                        + " "
                                        + part.name()
                                        + " "
                                        + part.quantity()
                                        + part.unit());
            book.write(out);
            return out.toByteArray();
        }
    }
}

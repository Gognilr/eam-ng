package com.plant.eam.report.web;

import com.plant.eam.report.app.*;
import com.plant.eam.report.app.MonthlyReports.*;
import com.plant.eam.report.app.ReportDesk.*;
import com.plant.eam.report.domain.ReviewPolicy.Target;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.*;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "reports")
@RequestMapping("/api/v1/report")
public class ReportsController {

    private final ReportDesk desk;
    private final MonthlyReports reports;

    public ReportsController(ReportDesk desk, MonthlyReports reports) {
        this.desk = desk;
        this.reports = reports;
    }

    @GetMapping("/catalog")
    @PreAuthorize("hasAuthority('report:kpi:view')")
    @Operation(operationId = "reports_catalog", summary = "本人报表与可用操作")
    public Landing landing() {
        return desk.landing();
    }

    @PostMapping("/kpi-definitions")
    @PreAuthorize("hasAuthority('report:config:edit')")
    @Operation(operationId = "reports_definition", summary = "版本化调整指标展示信息")
    public Definition configure(@Valid @RequestBody Definition edit) {
        return desk.configure(edit);
    }

    @PostMapping("/kpi-targets")
    @PreAuthorize("hasAuthority('report:target:edit')")
    @Operation(operationId = "reports_target", summary = "登记年度目标版本")
    public Target target(@Valid @RequestBody TargetEdit form) {
        return desk.target(form);
    }

    @PostMapping("/reports/{code}")
    @PreAuthorize("hasAuthority('report:kpi:view')")
    @Operation(operationId = "reports_detail", summary = "指标及同版原件下钻")
    public Edition detail(@PathVariable String code, @Valid @RequestBody ReportDesk.Range range) {
        return desk.sheet(code, range);
    }

    @PostMapping(
            value = "/reports/{code}/export",
            produces = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    @PreAuthorize("hasAuthority('report:kpi:view')")
    @Operation(operationId = "reports_export", summary = "导出有权指标及明细")
    public byte[] export(@PathVariable String code, @Valid @RequestBody ReportDesk.Range range) {
        return desk.sheetExcel(code, range);
    }

    @GetMapping("/home-cards")
    @PreAuthorize("hasAuthority('report:kpi:view')")
    @Operation(operationId = "reports_home", summary = "当前可见首页卡片")
    public Panel home() {
        return desk.panel(null, true);
    }

    @GetMapping("/dashboards/current/data")
    @PreAuthorize("hasAuthority('report:dashboard:view')")
    @Operation(operationId = "reports_panel", summary = "普通或大修管理看板")
    public Panel panel(@RequestParam(required = false) UUID project) {
        return desk.panel(project, false);
    }

    @PostMapping("/queries/run")
    @PreAuthorize("hasAuthority('report:query:use')")
    @Operation(operationId = "reports_query", summary = "按字段白名单分组")
    public QueryResult run(@Valid @RequestBody QueryRequest input) {
        return desk.run(input);
    }

    @PostMapping(
            value = "/queries/export",
            produces = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    @PreAuthorize("hasAuthority('report:query:use')")
    @Operation(operationId = "reports_queryExport", summary = "重新核权后导出自助结果")
    public byte[] excel(@Valid @RequestBody QueryRequest input) {
        return desk.excel(input);
    }

    @GetMapping("/queries")
    @PreAuthorize("hasAuthority('report:query:use')")
    @Operation(operationId = "reports_saved", summary = "个人和授权分享查询")
    public List<PersonalQuery> saved() {
        return desk.saved();
    }

    @PostMapping("/queries")
    @PreAuthorize("hasAuthority('report:query:use')")
    @Operation(operationId = "reports_save", summary = "保存个人查询")
    public UUID save(@Valid @RequestBody StoreQuery input) {
        return desk.save(input);
    }

    @PostMapping("/queries/{id}/actions/disable")
    @PreAuthorize("hasAuthority('report:query:use')")
    @Operation(operationId = "reports_disable", summary = "停止个人查询及分享")
    public void remove(@PathVariable UUID id) {
        desk.remove(id);
    }

    @GetMapping("/monthly-reports")
    @PreAuthorize("hasAuthority('report:monthly:view')")
    @Operation(operationId = "reports_months", summary = "月报目录")
    public List<ReportRef> months() {
        return reports.list();
    }

    @PostMapping("/monthly-reports")
    @PreAuthorize("hasAuthority('report:monthly:edit')")
    @Operation(operationId = "reports_generate", summary = "生成范围内月报草稿")
    public MonthlyVersion generate(@Valid @RequestBody GenerateReport input) {
        return reports.generate(input);
    }

    @GetMapping("/monthly-reports/{id}")
    @PreAuthorize("hasAuthority('report:monthly:view')")
    @Operation(operationId = "reports_month", summary = "回读月报及审批所见依据")
    public MonthlyVersion month(@PathVariable UUID id) {
        return reports.read(id);
    }

    @PostMapping("/monthly-reports/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('report:monthly:edit')")
    @Operation(operationId = "reports_step", summary = "补充、重算、提交审核或发布")
    public MonthlyVersion step(
            @PathVariable UUID id,
            @PathVariable String action,
            @Valid @RequestBody ReportEdit input) {
        return reports.step(id, action, input);
    }

    @GetMapping("/monthly-reports/{id}/archive/{kind}")
    @PreAuthorize("hasAuthority('report:monthly:view')")
    @Operation(operationId = "reports_archive", summary = "本版 PDF 或 Word 归档")
    public ResponseEntity<byte[]> file(@PathVariable UUID id, @PathVariable String kind) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .header(
                        "Content-Type",
                        "pdf".equals(kind)
                                ? "application/pdf"
                                : "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                .body(reports.download(id, kind));
    }
}

package com.plant.eam.specialty.web;

import com.plant.eam.asset.api.InspectionRegisterApi;
import com.plant.eam.print.api.PrintModelView;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.Compliance.*;
import com.plant.eam.specialty.app.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@PreAuthorize("hasAuthority('specialty:compliance:view')")
public class ComplianceController {
    private static final String ROOT = "/api/v1/specialty";
    private final ComplianceStore store;
    private final CompliancePlans plans;
    private final Examinations execution;
    private final ComplianceQueries queries;
    private final InspectionRegisterApi register;

    public ComplianceController(
            ComplianceStore store,
            CompliancePlans plans,
            Examinations execution,
            ComplianceQueries queries,
            InspectionRegisterApi register) {
        this.store = store;
        this.plans = plans;
        this.execution = execution;
        this.queries = queries;
        this.register = register;
    }

    @GetMapping(ROOT + "/compliance-tasks")
    @Operation(operationId = "specialty_tasks", summary = "期限矩阵、送检清单与年度计划")
    public List<ComplianceTask> list(@RequestParam(required = false) Integer year) {
        store.web("compliance:view");
        return store.list(null, year, false);
    }

    @GetMapping(ROOT + "/compliance-tasks/{id}")
    @Operation(operationId = "specialty_task", summary = "检验任务和历次报告")
    public TaskHistory detail(@PathVariable UUID id) {
        store.web("compliance:view");
        return store.detail(id);
    }

    @PostMapping(ROOT + "/compliance-items")
    @PreAuthorize("hasAuthority('specialty:compliance:edit')")
    @Operation(operationId = "specialty_enroll", summary = "按核定依据登记项目与器具")
    public ComplianceTask enroll(@Valid @RequestBody Enrollment body) {
        return plans.enroll(body);
    }

    @PostMapping(ROOT + "/compliance-tasks/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('specialty:compliance:execute')")
    @Operation(operationId = "specialty_act", summary = "委托、送出、返回、整改和复查")
    public TaskHistory act(
            @PathVariable UUID id,
            @PathVariable String action,
            @Valid @RequestBody ComplianceCommand body) {
        return execution.act(id, action, body);
    }

    @PostMapping(ROOT + "/se/self-checks")
    @PreAuthorize("hasAuthority('specialty:se:manage')")
    @Operation(operationId = "specialty_annual", summary = "同类设备批量年度自检")
    public List<TaskHistory> issue(@Valid @RequestBody CheckBatch body) {
        return execution.issue(body);
    }

    @GetMapping(ROOT + "/se/ledger/export")
    @PreAuthorize("hasAuthority('specialty:se:view')")
    @Operation(operationId = "specialty_ledger", summary = "按已发布监管模板取得台账")
    public List<PrintModelView> ledger() {
        return queries.ledger();
    }

    @GetMapping(ROOT + "/equipment/{id}/blocked")
    @Operation(operationId = "specialty_usage", summary = "合并当前禁用原因")
    public boolean blocked(@PathVariable UUID id) {
        return register.blocked(id);
    }

    @GetMapping(ROOT + "/meters/{id}/validity")
    @PreAuthorize("hasAuthority('specialty:meter:view')")
    @Operation(operationId = "specialty_validity", summary = "按检定原件查询仪器有效期")
    public MeterValidityApi.MeterValidity check(
            @PathVariable UUID id, @RequestParam LocalDate day) {
        return queries.check(id, day);
    }

    @PostMapping(ROOT + "/rad-sources")
    @PreAuthorize("hasAuthority('specialty:rad:edit')")
    @Operation(operationId = "specialty_source", summary = "登记放射源实物与所在位置")
    public RadiationApi.RadSourceRef record(@Valid @RequestBody SourceLocation body) {
        return queries.record(body);
    }

    @GetMapping(ROOT + "/rad-sources")
    @Operation(operationId = "specialty_locations", summary = "查询同位置放射源，不推定安全距离")
    public List<RadiationApi.RadSourceRef> nearby(@RequestParam UUID location) {
        return queries.nearby(location);
    }

    @GetMapping("/mapi/v1/specialty/tasks")
    @Tag(name = "inspection")
    @PreAuthorize("hasAuthority('specialty:compliance:execute')")
    @Operation(operationId = "inspection_complianceTasks", summary = "本机责任范围内的自做任务")
    public FieldWindow window() {
        return execution.window();
    }

    @PostMapping("/mapi/v1/specialty/tasks/{id}/actions/record")
    @Tag(name = "inspection")
    @PreAuthorize("hasAuthority('specialty:compliance:execute')")
    @Operation(operationId = "inspection_complianceRecord", summary = "实物复核、逐项记录及使用前检查")
    public ComplianceTask record(@PathVariable UUID id, @Valid @RequestBody FieldReading input) {
        return execution.field(id, input);
    }
}

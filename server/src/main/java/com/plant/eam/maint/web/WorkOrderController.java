package com.plant.eam.maint.web;

import com.plant.eam.maint.app.CompletionRecords.*;
import com.plant.eam.maint.app.SideMaterialRecords.*;
import com.plant.eam.maint.app.TemporaryRepairs.*;
import com.plant.eam.maint.app.WorkOrderService;
import com.plant.eam.maint.app.WorkOrderService.*;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/maint/work-orders")
@PreAuthorize("hasAuthority('maint:wo:view')")
public class WorkOrderController {
    private final WorkOrderService orders;

    public WorkOrderController(WorkOrderService orders) {
        this.orders = orders;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('maint:wo:create') and hasAuthority('maint:wo:view')")
    @Operation(operationId = "maint_work_order_create", summary = "按原安装受理故障报修")
    public WorkView create(@RequestBody @Valid FaultReport report) {
        return orders.create(report);
    }

    @GetMapping
    @Operation(operationId = "maint_work_order_list", summary = "本实物可见的工单")
    public List<WorkView> list(@RequestParam UUID equipmentId) {
        return orders.list(equipmentId);
    }

    @GetMapping("/{id}")
    @Operation(operationId = "maint_work_order_get", summary = "回读工单、可办动作和历史")
    public WorkView get(@PathVariable UUID id) {
        return orders.get(id);
    }

    @PostMapping("/{id}/actions/{action}")
    @Operation(operationId = "maint_work_order_act", summary = "按单据版本及当前资格办理工单")
    public WorkView act(
            @PathVariable UUID id,
            @PathVariable String action,
            @Valid @RequestBody WorkCommand command) {
        return orders.act(id, action, command);
    }

    @GetMapping("/{id}/logs")
    @Operation(operationId = "maint_completion_logs", summary = "本轮完工登记和本单可选照片")
    @PreAuthorize("hasAuthority('maint:wo:view') and hasAuthority('maint:wo:execute')")
    public CompletionLogView logs(@PathVariable UUID id) {
        return orders.logs(id);
    }

    @PostMapping("/{id}/logs")
    @Operation(operationId = "maint_completion_log_save", summary = "登记本轮指定完工照片和实际停机时段")
    @PreAuthorize("hasAuthority('maint:wo:view') and hasAuthority('maint:wo:execute')")
    public WorkView record(@PathVariable UUID id, @Valid @RequestBody CompletionLog input) {
        return orders.recordCompletion(id, input);
    }

    @GetMapping("/{id}/logs/side-materials")
    @Operation(operationId = "maint_side_usage", summary = "回读本单机旁实耗与已入账原行")
    @PreAuthorize(
            "hasAuthority('maint:wo:view') and hasAuthority('maint:wo:execute') and hasAuthority('spare:side:view') and hasAuthority('spare:side:manage')")
    public SideUsageView materials(@PathVariable UUID id) {
        return orders.materials(id);
    }

    @PostMapping("/{id}/logs/side-materials")
    @Operation(operationId = "maint_side_usage_save", summary = "登记本轮全机旁实耗，完工时扣库")
    @PreAuthorize(
            "hasAuthority('maint:wo:view') and hasAuthority('maint:wo:execute') and hasAuthority('spare:side:view') and hasAuthority('spare:side:manage')")
    public WorkView recordUsage(@PathVariable UUID id, @Valid @RequestBody SideUsageLog input) {
        return orders.recordUsage(id, input);
    }

    @GetMapping("/{id}/follow-ups")
    @Operation(operationId = "maint_follow_ups", summary = "查询有权查看的临时处理原单和跟踪工单")
    public List<FollowUpLink> followUps(@PathVariable UUID id) {
        return orders.followUps(id);
    }

    @PostMapping("/{id}/actions/complete-temporary")
    @Operation(operationId = "maint_complete_temporary", summary = "临时处理完工并生成或复用跟踪工单")
    public WorkView completeTemporary(
            @PathVariable UUID id, @Valid @RequestBody TemporaryCompletion input) {
        return orders.completeTemporary(id, input);
    }

    @GetMapping("/{id}/logs/side-returns")
    @Operation(operationId = "maint_side_returns", summary = "回读有原出库记录的机旁用料可退上限")
    public List<ReturnChoice> returns(@PathVariable UUID id) {
        return orders.returns(id);
    }

    @PostMapping("/{id}/logs/side-returns")
    @Operation(operationId = "maint_record_side_return", summary = "登记实际退回，完工核实入账")
    public WorkView recordReturn(@PathVariable UUID id, @Valid @RequestBody SideReturnLog input) {
        return orders.recordReturn(id, input);
    }
}

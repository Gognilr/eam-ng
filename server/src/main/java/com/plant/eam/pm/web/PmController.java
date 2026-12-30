package com.plant.eam.pm.web;

import com.plant.eam.maint.api.MaintenanceOrderApi;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.pm.app.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "pm")
@RequestMapping("/api/v1/pm")
@PreAuthorize("isAuthenticated()")
@Transactional
public class PmController {
    private final Board board;
    private final PmStore s;
    private final ShutdownBacklog pool;
    private final Plans plans;
    private final Procedures procedures;
    private final Standards standards;
    private final Deferrals deferrals;
    private final Lubrication lube;
    private final Demand demand;
    private final MaintenanceOrderApi orders;

    public PmController(
            Board board,
            PmStore s,
            ShutdownBacklog pool,
            Plans plans,
            Procedures procedures,
            Standards standards,
            Deferrals deferrals,
            Lubrication lube,
            Demand demand,
            MaintenanceOrderApi orders) {
        this.board = board;
        this.s = s;
        this.pool = pool;
        this.plans = plans;
        this.procedures = procedures;
        this.standards = standards;
        this.deferrals = deferrals;
        this.lube = lube;
        this.demand = demand;
        this.orders = orders;
    }

    @GetMapping("/register/{kind}")
    @Operation(operationId = "pm_list", summary = "维护清单与排程警告")
    public PmBoard list(@PathVariable String kind, @RequestParam(required = false) UUID parent) {
        return board.list(kind, parent);
    }

    @GetMapping("/register/{kind}/{id}")
    @Operation(operationId = "pm_detail", summary = "按当前范围回读")
    public PmView one(@PathVariable String kind, @PathVariable UUID id) {
        return board.detail(kind, id);
    }

    @GetMapping("/register/{kind}/{id}/history")
    @Operation(operationId = "pm_history", summary = "变更原件")
    public List<Board.History> history(@PathVariable String kind, @PathVariable UUID id) {
        return board.history(kind, id);
    }

    @PostMapping("/register/{kind}/{id}/actions/{action}")
    @Operation(operationId = "pm_action", summary = "按当前版本办理")
    public PmView action(
            @PathVariable String kind,
            @PathVariable UUID id,
            @PathVariable String action,
            @Valid @RequestBody PmAction cmd) {
        return board.act(kind, id, action, cmd);
    }

    @GetMapping("/work-orders/{id}")
    @Operation(operationId = "pm_origin", summary = "已授权工单的维护步骤与停机来源")
    @PreAuthorize("hasAuthority('maint:wo:view')")
    public MaintenanceOrderApi.Origin origin(@PathVariable UUID id) {
        return orders.origin(id);
    }

    @PostMapping("/backlog")
    @Operation(operationId = "pm_backlog", summary = "人工停机提报")
    public PmView backlog(@RequestParam UUID opId, @Valid @RequestBody Backlog input) {
        return board.detail("BACKLOG", pool.add("MANUAL", opId, input));
    }

    @PostMapping("/plans/{id}/items")
    @Operation(operationId = "pm_item", summary = "排入草稿或调整时间")
    public PmView item(
            @PathVariable UUID id,
            @RequestParam int version,
            @RequestParam(required = false) UUID item,
            @Valid @RequestBody Item input) {
        return board.view(plans.item(id, version, item, input));
    }

    @PostMapping("/plans/{id}/actions/change")
    @Operation(operationId = "pm_change", summary = "调整申请送审")
    public PmView change(@PathVariable UUID id, @Valid @RequestBody Change input) {
        return board.view(plans.change(id, input));
    }

    @PostMapping("/demand")
    @Operation(operationId = "pm_demand", summary = "需求、机旁库存及未核口径")
    public List<Demand.Line> demand(@RequestBody Demand.Selection input) {
        return demand.compute(input);
    }

    @PostMapping(
            value = "/demand.xlsx",
            produces = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    @Operation(operationId = "pm_excel", summary = "导出备件清单")
    public byte[] excel(@RequestBody Demand.Selection input) throws java.io.IOException {
        return demand.sheet(input);
    }

    @GetMapping(
            value = "/procedures/{id}/original.docx",
            produces = "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
    @Operation(operationId = "pm_word", summary = "导出指定规程原版")
    public byte[] word(@PathVariable UUID id) throws java.io.IOException {
        return demand.word(id);
    }

    @PostMapping("/plans")
    @Operation(operationId = "pm_createPlan", summary = "建立检修计划")
    @PreAuthorize("hasAuthority('pm:plan:compile')")
    public PmView createPlan(@Valid @RequestBody Plan input) {
        return board.view(plans.create(input));
    }

    @PostMapping("/capacities")
    @Operation(operationId = "pm_capacity", summary = "登记执行单位日负荷")
    @PreAuthorize("hasAuthority('pm:plan:compile')")
    public PmView capacity(@Valid @RequestBody Capacity input) {
        return board.view(plans.capacity(input));
    }

    @PostMapping("/procedures")
    @Operation(operationId = "pm_draft", summary = "编制规程")
    @PreAuthorize("hasAuthority('pm:proc:edit')")
    public PmView draft(@Valid @RequestBody Procedure input) {
        return board.view(procedures.draft(input));
    }

    @PostMapping("/standards")
    @Operation(operationId = "pm_standard", summary = "维护标准")
    @PreAuthorize("hasAuthority('pm:std:edit')")
    public PmView standard(@Valid @RequestBody Standard input) {
        return board.view(standards.define(input));
    }

    @PostMapping("/deferrals")
    @Operation(operationId = "pm_deferral", summary = "申请延期或跳过")
    @PreAuthorize("hasAuthority('pm:deferral:apply')")
    public PmView deferral(@Valid @RequestBody Deferral input) {
        return board.view(deferrals.request(input));
    }

    @PostMapping("/oil-products")
    @Operation(operationId = "pm_oil", summary = "登记油品")
    @PreAuthorize("hasAuthority('pm:lube:edit')")
    public PmView oil(@Valid @RequestBody Oil input) {
        return board.view(lube.oil(input));
    }

    @PostMapping("/lube-points")
    @Operation(operationId = "pm_point", summary = "润滑五定")
    @PreAuthorize("hasAuthority('pm:lube:edit')")
    public PmView point(@Valid @RequestBody Point input) {
        return board.view(lube.point(input));
    }
}

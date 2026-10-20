package com.plant.eam.asset.web;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.EquipmentChangeApplyService;
import com.plant.eam.common.PageResult;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/changes")
@PreAuthorize("hasAuthority('asset:change:view')")
public class EquipmentChangeController {
    private final EquipmentChangeQueryApi queries;
    private final EquipmentChangeApplyService applies;

    public EquipmentChangeController(
            EquipmentChangeQueryApi queries, EquipmentChangeApplyService applies) {
        this.queries = queries;
        this.applies = applies;
    }

    @GetMapping("/{id}")
    @Operation(operationId = "asset_change_get", summary = "按申请原三维范围读取设备变动申请详情")
    public EquipmentChangeRef get(@PathVariable UUID id) {
        return queries.get(id);
    }

    @GetMapping
    @Operation(operationId = "asset_change_list", summary = "按申请原三维范围分页读取设备变动申请")
    public PageResult<EquipmentChangeRef> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return queries.list(page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('asset:change:apply')")
    @Operation(operationId = "asset_change_create", summary = "创建设备变动申请")
    public EquipmentChangeRef create(@Valid @RequestBody EquipmentChangeCreateRequest request) {
        return applies.create(request);
    }

    @PostMapping("/{id}/actions/submit")
    @PreAuthorize("hasAuthority('asset:change:apply')")
    @Operation(operationId = "asset_change_submit", summary = "提交设备变动申请")
    public EquipmentChangeRef submit(
            @PathVariable UUID id, @Valid @RequestBody EquipmentChangeActionRequest request) {
        return applies.submit(id, request);
    }

    @PostMapping("/{id}/actions/cancel")
    @PreAuthorize("hasAuthority('asset:change:apply')")
    @Operation(operationId = "asset_change_cancel", summary = "撤销设备变动申请")
    public EquipmentChangeRef cancel(
            @PathVariable UUID id, @Valid @RequestBody EquipmentChangeActionRequest request) {
        return applies.cancel(id, request);
    }

    @PostMapping("/{id}/actions/execute")
    @PreAuthorize("hasAuthority('asset:change:execute')")
    @Operation(operationId = "asset_change_execute", summary = "执行设备变动申请")
    public EquipmentChangeRef execute(
            @PathVariable UUID id, @Valid @RequestBody EquipmentChangeActionRequest request) {
        return applies.execute(id, request);
    }
}

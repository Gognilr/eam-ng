package com.plant.eam.asset.web;

import com.plant.eam.asset.app.EquipmentReplacementService;
import com.plant.eam.asset.app.EquipmentReplacementService.*;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/replacements")
public class EquipmentReplacementController {
    private final EquipmentReplacementService service;

    public EquipmentReplacementController(EquipmentReplacementService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(
            "hasAuthority('asset:change:apply') and hasAuthority('asset:change:view') and hasAuthority('asset:equipment:view') and hasAuthority('asset:location:view')")
    @Operation(operationId = "asset_replacement_create", summary = "建立关联换装申请及拆装子项")
    public ReplacementView create(@Valid @RequestBody ReplacementInput input) {
        return service.create(input);
    }

    @GetMapping("/{id}")
    @PreAuthorize(
            "hasAuthority('asset:change:view') and hasAuthority('asset:equipment:view') and hasAuthority('asset:location:view')")
    @Operation(operationId = "asset_replacement_get", summary = "按关联申请读取换装原件")
    public ReplacementView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PostMapping("/{id}/actions/execute")
    @PreAuthorize(
            "hasAuthority('asset:change:view') and hasAuthority('asset:change:execute') and hasAuthority('asset:equipment:view') and hasAuthority('asset:location:view')")
    @Operation(operationId = "asset_replacement_execute", summary = "同一时刻原子办理两项已批准的拆装")
    public ReplacementView execute(
            @PathVariable UUID id, @Valid @RequestBody ReplacementExecution input) {
        return service.execute(id, input);
    }
}

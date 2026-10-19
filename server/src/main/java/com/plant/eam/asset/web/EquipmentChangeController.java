package com.plant.eam.asset.web;

import com.plant.eam.asset.api.*;
import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/changes")
@PreAuthorize("hasAuthority('asset:change:view')")
public class EquipmentChangeController {
    private final EquipmentChangeQueryApi queries;

    public EquipmentChangeController(EquipmentChangeQueryApi queries) {
        this.queries = queries;
    }

    @GetMapping("/{id}")
    @Operation(operationId = "asset_change_get", summary = "按申请原三维范围读取设备变动申请详情")
    public EquipmentChangeRef get(@PathVariable UUID id) {
        return queries.get(id);
    }
}

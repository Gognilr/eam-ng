package com.plant.eam.asset.web;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.EquipmentStatusChangeService;
import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/equipments/{id}/actions")
@PreAuthorize("hasAuthority('asset:equipment:status')")
public class EquipmentStatusController {
    private final EquipmentStatusChangeService service;

    public EquipmentStatusController(EquipmentStatusChangeService service) {
        this.service = service;
    }

    @PostMapping("/set-use-status")
    @Operation(operationId = "asset_equipment_set_use_status", summary = "在允许的五种状态间手工调整使用状态")
    public EquipmentRef use(
            @PathVariable UUID id, @RequestBody EquipmentStatusChangeRequest request) {
        return service.setUseStatus(id, request);
    }

    @PostMapping("/set-tech-status")
    @Operation(operationId = "asset_equipment_set_tech_status", summary = "独立评定设备技术状况")
    public EquipmentRef tech(
            @PathVariable UUID id, @RequestBody EquipmentStatusChangeRequest request) {
        return service.setTechStatus(id, request);
    }
}

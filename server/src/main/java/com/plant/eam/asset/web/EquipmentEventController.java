package com.plant.eam.asset.web;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.EquipmentCustomEventCreateService;
import com.plant.eam.asset.app.EquipmentEventVoidService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/equipments/{id}/events")
@PreAuthorize("hasAuthority('asset:equipment:record')")
public class EquipmentEventController {
    private final EquipmentEventVoidService service;
    private final EquipmentCustomEventCreateService creates;

    public EquipmentEventController(
            EquipmentEventVoidService service, EquipmentCustomEventCreateService creates) {
        this.service = service;
        this.creates = creates;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "asset_equipment_event_create", summary = "按当前模板手工新增CUSTOM专属履历")
    public EquipmentEventCreatedRef create(
            @PathVariable UUID id, @Valid @RequestBody EquipmentCustomEventCreateRequest request) {
        return creates.create(id, request);
    }

    @PostMapping("/{eventId}/actions/void")
    @Operation(operationId = "asset_equipment_event_void", summary = "按当前设备写范围作废履历，保留原记录和来源")
    public EquipmentEventRef voidEvent(
            @PathVariable UUID id,
            @PathVariable UUID eventId,
            @RequestBody EquipmentEventVoidRequest request) {
        return service.voidEvent(id, eventId, request);
    }
}

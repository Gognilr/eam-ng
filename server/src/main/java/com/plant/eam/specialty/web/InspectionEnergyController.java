package com.plant.eam.specialty.web;

import com.plant.eam.specialty.api.EnergyApi.*;
import com.plant.eam.specialty.app.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "inspection")
@RequestMapping("/mapi/v1/specialty/energy")
public class InspectionEnergyController {
    private final EnergyDesk desk;

    public InspectionEnergyController(EnergyDesk desk) {
        this.desk = desk;
    }

    @GetMapping("")
    @Operation(operationId = "inspectionEnergyList", summary = "专业联系单清单")
    @PreAuthorize("hasAuthority('specialty:energy:view')")
    public List<EnergyView> list() {
        return desk.list();
    }

    @GetMapping("/{id}")
    @Operation(operationId = "inspectionEnergyDetail", summary = "专业联系单详情")
    @PreAuthorize("hasAuthority('specialty:energy:view')")
    public EnergyView detail(@PathVariable UUID id) {
        return desk.detail(id);
    }

    @PostMapping("/{id}/actions/{action}")
    @Operation(operationId = "inspectionEnergyAct", summary = "专业联系单按版本办理")
    @PreAuthorize("hasAuthority('specialty:energy:view')")
    public EnergyView act(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestBody EnergyCommand request) {
        return desk.act(id, action, request);
    }
}

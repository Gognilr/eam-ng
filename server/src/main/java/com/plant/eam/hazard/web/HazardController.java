package com.plant.eam.hazard.web;

import com.plant.eam.hazard.api.HazardModel.*;
import com.plant.eam.hazard.app.HazardService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "hazard")
public class HazardController {
    private final HazardService service;

    public HazardController(HazardService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/hazard/hazards")
    @PreAuthorize("hasAuthority('hazard:hazard:view')")
    @Operation(operationId = "hazard_hazards", summary = "核实工作台")
    public HazardDesk hazards() {
        return service.list(false, false);
    }

    @GetMapping("/api/v1/hazard/my-reports")
    @PreAuthorize("hasAuthority('hazard:hazard:report')")
    @Operation(operationId = "hazard_mine", summary = "本人实名初报及进度")
    public HazardDesk mine() {
        return service.list(false, true);
    }

    @PostMapping("/api/v1/hazard/hazards")
    @PreAuthorize("hasAuthority('hazard:hazard:report')")
    @Operation(operationId = "hazard_report", summary = "实名初报或转入异常原件")
    public HazardReceipt report(
            @Valid @RequestBody HazardReport body, @RequestHeader("Idempotency-Key") UUID key) {
        return service.report(false, body, key);
    }

    @PostMapping("/api/v1/hazard/hazards/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('hazard:hazard:view') or hasAuthority('hazard:hazard:report')")
    @Operation(operationId = "hazard_decide", summary = "原核实人按版本办理")
    public HazardReceipt decide(
            @PathVariable UUID id,
            @PathVariable String action,
            @Valid @RequestBody HazardDecision body,
            @RequestHeader("Idempotency-Key") UUID key) {
        return service.decide(false, id, action, body, key);
    }

    @GetMapping("/mapi/v1/hazard/hazards")
    @PreAuthorize("hasAuthority('hazard:hazard:view')")
    @Operation(operationId = "hazard_mhazards", summary = "核实工作台")
    public HazardDesk mhazards() {
        return service.list(true, false);
    }

    @GetMapping("/mapi/v1/hazard/my-reports")
    @PreAuthorize("hasAuthority('hazard:hazard:report')")
    @Operation(operationId = "hazard_mmine", summary = "本人实名初报及进度")
    public HazardDesk mmine() {
        return service.list(true, true);
    }

    @PostMapping("/mapi/v1/hazard/hazards")
    @PreAuthorize("hasAuthority('hazard:hazard:report')")
    @Operation(operationId = "hazard_mreport", summary = "实名初报或转入异常原件")
    public HazardReceipt mreport(
            @Valid @RequestBody HazardReport body, @RequestHeader("Idempotency-Key") UUID key) {
        return service.report(true, body, key);
    }

    @PostMapping("/mapi/v1/hazard/hazards/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('hazard:hazard:view') or hasAuthority('hazard:hazard:report')")
    @Operation(operationId = "hazard_mdecide", summary = "原核实人按版本办理")
    public HazardReceipt mdecide(
            @PathVariable UUID id,
            @PathVariable String action,
            @Valid @RequestBody HazardDecision body,
            @RequestHeader("Idempotency-Key") UUID key) {
        return service.decide(true, id, action, body, key);
    }
}

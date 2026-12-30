package com.plant.eam.permit.web;

import com.plant.eam.contractor.api.ProjectAdmissionApi;
import com.plant.eam.permit.api.PermitModel.*;
import com.plant.eam.permit.app.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "inspection")
@RequestMapping("/mapi/v1/permits")
public class InspectionPermitController {
    private final PermitDesk desk;

    public InspectionPermitController(PermitDesk desk) {
        this.desk = desk;
    }

    @GetMapping("")
    @Operation(operationId = "inspectionPermitList", summary = "综合许可清单")
    @PreAuthorize("hasAuthority('permit:permit:view')")
    public PermitDeskView list() {
        return desk.list();
    }

    @GetMapping("/{id}")
    @Operation(operationId = "inspectionPermitDetail", summary = "综合许可详情")
    @PreAuthorize("hasAuthority('permit:permit:view')")
    public PermitView detail(@PathVariable UUID id) {
        return desk.detail(id);
    }

    @PostMapping("/{id}/actions/{action}")
    @Operation(operationId = "inspectionPermitAct", summary = "综合许可按版本办理")
    @PreAuthorize("hasAuthority('permit:permit:view')")
    public PermitView act(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestBody PermitCommand request) {
        return desk.act(id, action, request);
    }

    @PostMapping("/{id}/pass")
    @Operation(operationId = "inspectionPermitIdentity", summary = "综合许可扫证现场核人")
    @PreAuthorize("hasAuthority('permit:permit:view')")
    public ProjectAdmissionApi.Identity identity(
            @PathVariable UUID id, @RequestBody PermitScan request) {
        return desk.inspect(id, request);
    }
}

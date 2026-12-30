package com.plant.eam.permit.web;

import com.plant.eam.permit.api.PermitModel.*;
import com.plant.eam.permit.app.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "permits")
@RequestMapping("/api/v1/permits")
public class WebPermitController {
    private final PermitDesk desk;

    public WebPermitController(PermitDesk desk) {
        this.desk = desk;
    }

    @GetMapping("")
    @Operation(operationId = "webPermitList", summary = "综合许可清单")
    @PreAuthorize("hasAuthority('permit:permit:view')")
    public PermitDeskView list() {
        return desk.list();
    }

    @GetMapping("/{id}")
    @Operation(operationId = "webPermitDetail", summary = "综合许可详情")
    @PreAuthorize("hasAuthority('permit:permit:view')")
    public PermitView detail(@PathVariable UUID id) {
        return desk.detail(id);
    }

    @PostMapping("")
    @Operation(operationId = "webPermitCreate", summary = "综合许可编制申请")
    @PreAuthorize("hasAuthority('permit:permit:view')")
    public PermitView create(@RequestBody PermitCreate request) {
        return desk.create(request);
    }

    @GetMapping("/policy")
    @Operation(operationId = "webPermitPolicy", summary = "综合许可分项模板与规则")
    @PreAuthorize("hasAuthority('permit:permit:view')")
    public PermitPolicy policy() {
        return desk.policy();
    }

    @PostMapping("/{id}/actions/{action}")
    @Operation(operationId = "webPermitAct", summary = "综合许可按版本办理")
    @PreAuthorize("hasAuthority('permit:permit:view')")
    public PermitView act(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestBody PermitCommand request) {
        if (!"stop".equals(action)) throw PermitStore.denied();
        return desk.act(id, action, request);
    }
}

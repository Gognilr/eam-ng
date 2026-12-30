package com.plant.eam.moc.web;

import com.plant.eam.moc.api.MocModel.*;
import com.plant.eam.moc.app.*;
import io.swagger.v3.oas.annotations.Operation;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@PreAuthorize("hasAuthority('moc:moc:view')")
public class MocController {
    private static final String ROOT = "/api/v1/moc/mocs";
    private final ChangeManagement desk;

    public MocController(ChangeManagement desk) {
        this.desk = desk;
    }

    @PutMapping("/api/v1/moc/checklist-templates")
    @Operation(operationId = "moc_template", summary = "保存验证检查表")
    @PreAuthorize("hasAuthority('moc:config:edit')")
    public MocBoard template(@RequestBody MocTemplate input) {
        return desk.template(input);
    }

    @GetMapping(ROOT)
    @Operation(operationId = "moc_list", summary = "变更台账")
    public MocBoard list() {
        return desk.board();
    }

    @GetMapping(ROOT + "/{id}")
    @Operation(operationId = "moc_view", summary = "变更详情和办理记录")
    public MocView view(@PathVariable UUID id) {
        return desk.view(id);
    }

    @PostMapping(ROOT)
    @PreAuthorize("hasAuthority('moc:moc:apply')")
    @Operation(operationId = "moc_create", summary = "变更申请")
    public MocView create(@RequestHeader("Idempotency-Key") UUID key, @RequestBody MocDraft input) {
        return desk.create(key, input);
    }

    @PostMapping(ROOT + "/{id}/actions/{action}")
    @Operation(operationId = "moc_act", summary = "按原版本办理变更业务")
    public MocView act(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestBody MocCommand input) {
        return desk.act(id, action, key, input);
    }
}

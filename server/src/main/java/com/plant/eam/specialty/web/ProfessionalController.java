package com.plant.eam.specialty.web;

import com.plant.eam.specialty.api.ProfessionalModel.*;
import com.plant.eam.specialty.app.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@PreAuthorize("hasAuthority('specialty:compliance:view')")
public class ProfessionalController {
    static final String ROOT = "/api/v1/specialty/records";
    static final String MOBILE = "/mapi/v1/specialty/records";
    private final ComplianceStore store;
    private final ProfessionalStore records;
    private final ProfessionalActions actions;
    private final ProfessionalBoard board;
    private final JointInspection joints;

    public ProfessionalController(
            ComplianceStore store,
            ProfessionalStore records,
            ProfessionalActions actions,
            ProfessionalBoard board,
            JointInspection joints) {
        this.store = store;
        this.records = records;
        this.actions = actions;
        this.board = board;
        this.joints = joints;
    }

    @GetMapping(ROOT)
    @Operation(operationId = "specialty_records", summary = "专业计划及统计试算")
    public SpecBoard list(@RequestParam(required = false) OffsetDateTime at) {
        return board.board(at);
    }

    @GetMapping(ROOT + "/{id}")
    @Operation(operationId = "specialty_record", summary = "原件、定值版次及检测历史")
    public SpecDetail detail(@PathVariable UUID id) {
        store.web("compliance:view");
        return board.detail(id);
    }

    @GetMapping(ROOT + "/{id}/candidates")
    @Operation(operationId = "specialty_candidates", summary = "按日期、资格及焊接项目过滤候选人员")
    public List<SpecPerson> candidates(
            @PathVariable UUID id, @RequestParam LocalDate day, @RequestParam boolean welding) {
        store.web("compliance:view");
        return joints.candidates(records.get(id, false), day, welding);
    }

    @PostMapping(ROOT)
    @Operation(operationId = "specialty_register", summary = "按实物与安装建立专业档案")
    public SpecDetail create(@RequestBody SpecCreate body) {
        return actions.create(body);
    }

    @PostMapping(ROOT + "/{id}/actions/{action}")
    @Operation(operationId = "specialty_handle", summary = "专业检测、变更、整改和复检")
    public SpecDetail act(
            @PathVariable UUID id, @PathVariable String action, @RequestBody SpecInput body) {
        return actions.act(id, action, body);
    }

    @PostMapping(ROOT + "/imports")
    @Operation(operationId = "specialty_import", summary = "外委测厚和密封点检测清单")
    public List<SpecReceipt> upload(@RequestBody List<SpecUpload> rows) {
        return actions.upload(rows);
    }

    @GetMapping(MOBILE)
    @Tag(name = "inspection")
    @PreAuthorize(
            "hasAuthority('specialty:compliance:execute') and hasAuthority('specialty:compliance:view')")
    @Operation(operationId = "inspection_professionalTasks", summary = "本人专业检测和焊接任务")
    public SpecWindow window() {
        return actions.window();
    }

    @PostMapping(MOBILE + "/{id}/actions/{action}")
    @Tag(name = "inspection")
    @PreAuthorize(
            "hasAuthority('specialty:compliance:execute') and hasAuthority('specialty:compliance:view')")
    @Operation(operationId = "inspection_professionalRecord", summary = "原机专业记录及原号回执")
    public SpecReceipt record(
            @PathVariable UUID id, @PathVariable String action, @RequestBody SpecInput body) {
        return actions.field(id, action, body);
    }
}

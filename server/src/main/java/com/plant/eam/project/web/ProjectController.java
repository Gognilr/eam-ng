package com.plant.eam.project.web;

import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.project.app.*;
import io.swagger.v3.oas.annotations.Operation;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@PreAuthorize("hasAuthority('project:project:view')")
public class ProjectController {
    private static final String ROOT = "/api/v1/project/projects";
    private final Engineering desk;
    private final ProjectTypes types;

    public ProjectController(Engineering desk, ProjectTypes types) {
        this.desk = desk;
        this.types = types;
    }

    @PutMapping("/api/v1/project/types")
    @Operation(operationId = "project_configure", summary = "保存项目类型版本")
    @PreAuthorize("hasAuthority('project:config:edit')")
    public List<ProjectType> configure(@RequestBody ProjectType input) {
        return types.configure(input);
    }

    @GetMapping("/api/v1/project/types")
    @Operation(operationId = "project_types", summary = "项目类型清单")
    public List<ProjectType> types() {
        return types.types();
    }

    @GetMapping(ROOT)
    @Operation(operationId = "project_list", summary = "工程台账")
    public ProjectBoard list() {
        return desk.board();
    }

    @GetMapping(ROOT + "/{id}")
    @Operation(operationId = "project_view", summary = "工程详情和办理记录")
    public ProjectView view(@PathVariable UUID id) {
        return desk.view(id);
    }

    @PostMapping(ROOT)
    @PreAuthorize("hasAuthority('project:project:apply')")
    @Operation(operationId = "project_create", summary = "工程申请")
    public ProjectView create(
            @RequestHeader("Idempotency-Key") UUID key, @RequestBody Application input) {
        return desk.create(key, input);
    }

    @PostMapping(ROOT + "/{id}/actions/{action}")
    @Operation(operationId = "project_act", summary = "按原版本办理工程业务")
    public ProjectView act(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestBody ProjectCommand input) {
        return desk.act(id, action, key, input);
    }

    @GetMapping(ROOT + "/by-order/{id}")
    @Operation(operationId = "project_source", summary = "从来源或执行工单回查项目")
    public ProjectView byOrder(@PathVariable UUID id) {
        return desk.byOrder(id);
    }
}

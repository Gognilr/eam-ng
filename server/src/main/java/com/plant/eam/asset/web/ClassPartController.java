package com.plant.eam.asset.web;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.ClassPartMaintenanceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/classes/{id}/parts")
public class ClassPartController {
    private final ClassPartMaintenanceService commands;

    public ClassPartController(ClassPartMaintenanceService commands) {
        this.commands = commands;
    }

    @GetMapping("/{partId}")
    @PreAuthorize("hasAuthority('asset:class:view')")
    @Operation(operationId = "asset_class_part_get", summary = "读取部位及当前可用维护动作")
    public ClassPartView get(@PathVariable("id") UUID classId, @PathVariable UUID partId) {
        return commands.get(classId, partId);
    }

    @PostMapping
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('asset:class:view') and hasAuthority('asset:class:edit')")
    @Operation(operationId = "asset_class_part_create", summary = "新增分类部位")
    public ResponseEntity<ClassPartView> create(
            @PathVariable("id") UUID classId, @Valid @RequestBody ClassPartCreateRequest request) {
        var result = commands.create(classId, request);
        return ResponseEntity.created(
                        URI.create(
                                "/api/v1/asset/classes/"
                                        + classId
                                        + "/parts/"
                                        + result.part().id()))
                .body(result);
    }

    @PutMapping("/{partId}")
    @PreAuthorize("hasAuthority('asset:class:view') and hasAuthority('asset:class:edit')")
    @Operation(operationId = "asset_class_part_update", summary = "修改部位名称与排序，保留编码及所属分类")
    public ClassPartView update(
            @PathVariable("id") UUID classId,
            @PathVariable UUID partId,
            @Valid @RequestBody ClassPartUpdateRequest request) {
        return commands.update(classId, partId, request);
    }

    @PostMapping("/{partId}/actions/enable")
    @PreAuthorize("hasAuthority('asset:class:view') and hasAuthority('asset:class:edit')")
    @Operation(operationId = "asset_class_part_enable", summary = "启用分类部位")
    public ClassPartView enable(
            @PathVariable("id") UUID classId,
            @PathVariable UUID partId,
            @Valid @RequestBody StateRequest request) {
        return commands.status(classId, partId, request.version(), true, request.reason());
    }

    @PostMapping("/{partId}/actions/disable")
    @PreAuthorize("hasAuthority('asset:class:view') and hasAuthority('asset:class:edit')")
    @Operation(operationId = "asset_class_part_disable", summary = "停用分类部位并保留记录与编码")
    public ClassPartView disable(
            @PathVariable("id") UUID classId,
            @PathVariable UUID partId,
            @Valid @RequestBody StateRequest request) {
        return commands.status(classId, partId, request.version(), false, request.reason());
    }

    @Schema(
            name = "ClassPartStateRequest",
            additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record StateRequest(
            @NotNull @Min(0) Integer version, @NotBlank @Size(min = 1, max = 300) String reason) {
        @JsonAnySetter
        public void rejectUnsupportedField(String field, Object value) {
            throw new IllegalArgumentException("部位启停请求含未支持字段");
        }
    }
}

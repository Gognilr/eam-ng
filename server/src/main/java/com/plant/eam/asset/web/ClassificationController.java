package com.plant.eam.asset.web;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.plant.eam.asset.api.ClassPartRef;
import com.plant.eam.asset.api.ClassificationRef;
import com.plant.eam.asset.api.ClassificationTemplateBindingResult;
import com.plant.eam.asset.api.ClassificationUpdateRequest;
import com.plant.eam.asset.app.ClassPartQueryService;
import com.plant.eam.asset.app.ClassificationMaintenanceService;
import com.plant.eam.asset.app.ClassificationQueryService;
import com.plant.eam.asset.app.ClassificationTemplateBindingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/asset/classes")
public class ClassificationController {
    private final ClassificationQueryService query;
    private final ClassPartQueryService parts;
    private final ClassificationTemplateBindingService bindings;
    private final ClassificationMaintenanceService commands;
    private final com.plant.eam.asset.app.ClassificationCreationService creation;

    public ClassificationController(
            ClassificationQueryService query,
            ClassPartQueryService parts,
            ClassificationTemplateBindingService bindings,
            ClassificationMaintenanceService commands,
            com.plant.eam.asset.app.ClassificationCreationService creation) {
        this.query = query;
        this.parts = parts;
        this.bindings = bindings;
        this.commands = commands;
        this.creation = creation;
    }

    @PostMapping
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('asset:class:view') and hasAuthority('asset:class:edit')")
    @Operation(operationId = "asset_class_create", summary = "创建范围内专业根或下级分类，自动生成内部编码")
    public org.springframework.http.ResponseEntity<ClassificationRef> create(
            @Valid @RequestBody com.plant.eam.asset.api.ClassificationCreateRequest request) {
        var result = creation.create(request);
        return org.springframework.http.ResponseEntity.created(
                        java.net.URI.create("/api/v1/asset/classes/" + result.id()))
                .body(result);
    }

    @GetMapping("/tree")
    @PreAuthorize("hasAuthority('asset:class:view')")
    @Operation(operationId = "asset_class_tree", summary = "懒加载当前资产域和专业范围内分类")
    public List<ClassificationRef> tree(@RequestParam(required = false) UUID parentId) {
        return query.tree(parentId);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('asset:class:view')")
    @Operation(operationId = "asset_class_get", summary = "读取范围内分类")
    public ClassificationRef get(@PathVariable UUID id) {
        return query.get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('asset:class:view') and hasAuthority('asset:class:edit')")
    @Operation(operationId = "asset_class_update", summary = "维护分类名称排序及子类本地策略，保留结构与历史")
    public ClassificationRef update(
            @PathVariable UUID id, @Valid @RequestBody ClassificationUpdateRequest request) {
        return commands.update(id, request);
    }

    @GetMapping("/{id}/parts")
    @PreAuthorize("hasAuthority('asset:class:view')")
    @Operation(operationId = "asset_class_parts", summary = "读取所属分类范围内的部位字典")
    public List<ClassPartRef> parts(@PathVariable UUID id) {
        return parts.list(id);
    }

    @PostMapping("/{id}/actions/bind-template")
    @PreAuthorize(
            "hasAuthority('asset:class:view') and hasAuthority('asset:class:edit') and hasAuthority('sys:attr:view')")
    @Operation(operationId = "asset_class_bind_template", summary = "复制已发布定义为子类独立模板，保留源绑定")
    public ClassificationTemplateBindingResult bind(
            @PathVariable UUID id, @Valid @RequestBody BindTemplateRequest request) {
        return bindings.bind(
                id,
                request.version(),
                request.sourceTemplateId(),
                request.sourceVersion(),
                request.reason());
    }

    @Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record BindTemplateRequest(
            @NotNull @Min(0) Integer version,
            @NotNull UUID sourceTemplateId,
            @NotNull @Min(0) Long sourceVersion,
            @NotBlank @Size(min = 1, max = 300) String reason) {
        @JsonAnySetter
        public void rejectUnsupportedField(String field, Object value) {
            throw new IllegalArgumentException("分类模板绑定请求含未支持字段");
        }
    }

    @PostMapping("/{id}/actions/enable")
    @PreAuthorize("hasAuthority('asset:class:view') and hasAuthority('asset:class:edit')")
    @Operation(operationId = "asset_class_enable", summary = "启用分类，要求祖先全部启用")
    public ClassificationRef enable(
            @PathVariable UUID id, @Valid @RequestBody StatusRequest request) {
        return commands.status(id, request.version(), true, request.reason());
    }

    @PostMapping("/{id}/actions/disable")
    @PreAuthorize("hasAuthority('asset:class:view') and hasAuthority('asset:class:edit')")
    @Operation(operationId = "asset_class_disable", summary = "停用目标分类，保留子树及历史引用")
    public ClassificationRef disable(
            @PathVariable UUID id, @Valid @RequestBody StatusRequest request) {
        return commands.status(id, request.version(), false, request.reason());
    }

    @Schema(
            name = "ClassificationStateRequest",
            additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record StatusRequest(
            @NotNull @Min(0) Integer version, @NotBlank @Size(min = 1, max = 300) String reason) {
        @JsonAnySetter
        public void rejectUnsupportedField(String field, Object value) {
            throw new IllegalArgumentException("分类启停请求含未支持字段");
        }
    }
}

package com.plant.eam.asset.web;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.plant.eam.asset.api.ModelApi;
import com.plant.eam.asset.api.ModelCreateRequest;
import com.plant.eam.asset.api.ModelUpdateRequest;
import com.plant.eam.asset.api.ModelView;
import com.plant.eam.asset.app.ModelCreationService;
import com.plant.eam.asset.app.ModelLifecycleService;
import com.plant.eam.asset.app.ModelMaintenanceService;
import com.plant.eam.common.PageResult;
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
@RequestMapping("/api/v1/asset/models")
@PreAuthorize("hasAuthority('asset:model:edit') and hasAuthority('asset:class:view')")
public class ModelController {
    private final ModelApi models;
    private final ModelCreationService creation;
    private final ModelLifecycleService lifecycle;
    private final ModelMaintenanceService maintenance;

    public ModelController(
            ModelApi models,
            ModelCreationService creation,
            ModelLifecycleService lifecycle,
            ModelMaintenanceService maintenance) {
        this.models = models;
        this.creation = creation;
        this.lifecycle = lifecycle;
        this.maintenance = maintenance;
    }

    @GetMapping
    @Operation(operationId = "asset_model_list", summary = "按所属分类范围分页读取型号历史目录")
    public PageResult<ModelView> list(
            @RequestParam UUID classId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return models.list(classId, page, size);
    }

    @GetMapping("/{id}")
    @Operation(operationId = "asset_model_get", summary = "读取范围内型号及存量参数版本")
    public ModelView get(@PathVariable UUID id) {
        return models.get(id);
    }

    @PostMapping
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    @Operation(operationId = "asset_model_create", summary = "新建范围内型号并校验当前适用模板的部分默认参数")
    public ResponseEntity<ModelView> create(@Valid @RequestBody ModelCreateRequest request) {
        var row = creation.create(request);
        return ResponseEntity.created(URI.create("/api/v1/asset/models/" + row.id())).body(row);
    }

    @PutMapping("/{id}")
    @Operation(operationId = "asset_model_update", summary = "维护型号参数与备注，保留制造商编号分类及历史")
    public ModelView update(@PathVariable UUID id, @Valid @RequestBody ModelUpdateRequest request) {
        return maintenance.update(id, request);
    }

    @PostMapping("/{id}/actions/enable")
    @Operation(operationId = "asset_model_enable", summary = "核实时引用状态并启用型号，保留旧参数版本")
    public ModelView enable(@PathVariable UUID id, @Valid @RequestBody StateRequest request) {
        return lifecycle.status(id, request.version(), true, request.reason());
    }

    @PostMapping("/{id}/actions/disable")
    @Operation(operationId = "asset_model_disable", summary = "停用型号并保留参数、版本和全部历史引用")
    public ModelView disable(@PathVariable UUID id, @Valid @RequestBody StateRequest request) {
        return lifecycle.status(id, request.version(), false, request.reason());
    }

    @Schema(
            name = "ModelStateRequest",
            additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record StateRequest(
            @NotNull @Min(0) Integer version, @NotBlank @Size(min = 1, max = 300) String reason) {
        @JsonAnySetter
        public void rejectUnsupportedField(String field, Object value) {
            throw new IllegalArgumentException("型号启停请求含未支持字段");
        }
    }
}

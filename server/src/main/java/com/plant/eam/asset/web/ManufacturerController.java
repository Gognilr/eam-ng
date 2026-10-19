package com.plant.eam.asset.web;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.ManufacturerMaintenanceService;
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
@RequestMapping("/api/v1/asset/manufacturers")
@PreAuthorize("hasAuthority('asset:model:edit')")
public class ManufacturerController {
    private final ManufacturerMaintenanceService service;

    public ManufacturerController(ManufacturerMaintenanceService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(operationId = "asset_manufacturer_list", summary = "分页读取共享制造商目录，保留停用记录")
    public PageResult<ManufacturerView> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.list(page, size);
    }

    @GetMapping("/{id}")
    @Operation(operationId = "asset_manufacturer_get", summary = "读取共享制造商及当前维护动作")
    public ManufacturerView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PostMapping
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    @Operation(operationId = "asset_manufacturer_create", summary = "新增共享制造商")
    public ResponseEntity<ManufacturerView> create(
            @Valid @RequestBody ManufacturerCreateRequest request) {
        var row = service.create(request);
        return ResponseEntity.created(URI.create("/api/v1/asset/manufacturers/" + row.id()))
                .body(row);
    }

    @PutMapping("/{id}")
    @Operation(operationId = "asset_manufacturer_update", summary = "维护共享制造商公开资料")
    public ManufacturerView update(
            @PathVariable UUID id, @Valid @RequestBody ManufacturerUpdateRequest request) {
        return service.update(id, request);
    }

    @PostMapping("/{id}/actions/enable")
    @Operation(operationId = "asset_manufacturer_enable", summary = "启用共享制造商")
    public ManufacturerView enable(
            @PathVariable UUID id, @Valid @RequestBody StateRequest request) {
        return service.status(id, request.version(), true, request.reason());
    }

    @PostMapping("/{id}/actions/disable")
    @Operation(operationId = "asset_manufacturer_disable", summary = "停用共享制造商并保留型号状态和全部历史引用")
    public ManufacturerView disable(
            @PathVariable UUID id, @Valid @RequestBody StateRequest request) {
        return service.status(id, request.version(), false, request.reason());
    }

    @Schema(
            name = "ManufacturerStateRequest",
            additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record StateRequest(
            @NotNull @Min(0) Integer version, @NotBlank @Size(min = 1, max = 300) String reason) {
        @JsonAnySetter
        public void rejectUnsupportedField(String field, Object value) {
            throw new IllegalArgumentException("制造商启停请求含未支持字段");
        }
    }
}

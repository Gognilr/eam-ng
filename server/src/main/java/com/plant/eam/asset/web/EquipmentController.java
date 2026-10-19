package com.plant.eam.asset.web;

import com.plant.eam.asset.api.EquipmentApi;
import com.plant.eam.asset.api.EquipmentArchiveApi;
import com.plant.eam.asset.api.EquipmentArchiveRef;
import com.plant.eam.asset.api.EquipmentCreateRequest;
import com.plant.eam.asset.api.EquipmentCreatedRef;
import com.plant.eam.asset.api.EquipmentEventRef;
import com.plant.eam.asset.api.EquipmentHistoryApi;
import com.plant.eam.asset.api.EquipmentRef;
import com.plant.eam.asset.api.EquipmentUpdateRequest;
import com.plant.eam.asset.api.EquipmentUpdatedRef;
import com.plant.eam.asset.app.EquipmentCreationService;
import com.plant.eam.asset.app.EquipmentUpdateService;
import com.plant.eam.common.PageResult;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/equipments")
@PreAuthorize("hasAuthority('asset:equipment:view')")
public class EquipmentController {
    private final EquipmentApi equipments;
    private final EquipmentHistoryApi history;
    private final EquipmentArchiveApi archive;
    private final EquipmentUpdateService updates;
    private final EquipmentCreationService creations;

    public EquipmentController(
            EquipmentApi equipments,
            EquipmentHistoryApi history,
            EquipmentArchiveApi archive,
            EquipmentUpdateService updates,
            EquipmentCreationService creations) {
        this.equipments = equipments;
        this.history = history;
        this.archive = archive;
        this.updates = updates;
        this.creations = creations;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('asset:equipment:edit')")
    @Operation(operationId = "asset_equipment_create", summary = "首次建立设备台账及可选初始安装，完整参数与文件同事务保存")
    public EquipmentCreatedRef create(@Valid @RequestBody EquipmentCreateRequest request) {
        return creations.create(request);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('asset:equipment:edit')")
    @Operation(operationId = "asset_equipment_update", summary = "维护设备通用档案与完整参数，保留字段前后值及全部历史")
    public EquipmentUpdatedRef update(
            @PathVariable UUID id, @Valid @RequestBody EquipmentUpdateRequest request) {
        return updates.update(id, request);
    }

    @GetMapping
    @Operation(operationId = "asset_equipment_list", summary = "按当前三维范围分页读取设备基础台账")
    public PageResult<EquipmentRef> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return equipments.list(page, size);
    }

    @GetMapping("/{id}")
    @Operation(operationId = "asset_equipment_get", summary = "读取当前范围内设备通用档案与原技术参数")
    public EquipmentArchiveRef get(@PathVariable UUID id) {
        return archive.get(id);
    }

    @GetMapping("/{id}/timeline")
    @Operation(operationId = "asset_equipment_timeline", summary = "读取当前范围内设备履历原始摘要及作废历史")
    public PageResult<EquipmentEventRef> timeline(
            @PathVariable UUID id,
            @RequestParam(required = false) String eventType,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return history.timeline(id, eventType, page, size);
    }
}

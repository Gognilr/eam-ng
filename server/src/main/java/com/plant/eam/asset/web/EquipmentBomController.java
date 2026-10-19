package com.plant.eam.asset.web;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.PageResult;
import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@PreAuthorize("hasAuthority('asset:bom:edit')")
public class EquipmentBomController {
    private final EquipmentBomApi bom;

    public EquipmentBomController(EquipmentBomApi bom) {
        this.bom = bom;
    }

    @GetMapping("/api/v1/asset/equipments/{id}/bom")
    @Operation(operationId = "asset_equipment_bom", summary = "按设备READ范围读取本设备有效BOM，不隐式继承型号")
    public PageResult<BomRef> equipment(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return bom.equipment(id, page, size);
    }

    @GetMapping("/api/v1/asset/models/{id}/bom")
    @Operation(operationId = "asset_model_bom", summary = "按型号所属分类READ范围读取本型号有效BOM")
    public PageResult<BomRef> model(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return bom.model(id, page, size);
    }
}

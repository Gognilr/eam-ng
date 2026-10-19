package com.plant.eam.asset.web;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.EquipmentSubRowSaveService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/equipments/{id}/sub-rows")
@PreAuthorize("hasAuthority('asset:equipment:edit')")
public class EquipmentSubRowController {
    private final EquipmentSubRowApi rows;
    private final EquipmentSubRowSaveService saves;

    public EquipmentSubRowController(EquipmentSubRowApi rows, EquipmentSubRowSaveService saves) {
        this.rows = rows;
        this.saves = saves;
    }

    @GetMapping("/{subtableCode}")
    @Operation(operationId = "asset_equipment_sub_rows", summary = "读取设备子表原始行及历史模板版本")
    public List<EquipmentSubRowRef> list(@PathVariable UUID id, @PathVariable String subtableCode) {
        return rows.list(id, subtableCode);
    }

    @PutMapping("/{subtableCode}")
    @Operation(operationId = "asset_equipment_save_sub_rows", summary = "保存设备子表完整新修订，保留全部历史行")
    public EquipmentSubRowsSavedRef save(
            @PathVariable UUID id,
            @PathVariable String subtableCode,
            @Valid @RequestBody EquipmentSubRowsSaveRequest request) {
        var saved =
                saves.save(
                        id,
                        subtableCode,
                        request.getVersion(),
                        request.getAttrVersionId(),
                        request.getRows().stream()
                                .map(
                                        row ->
                                                new EquipmentSubRowSaveService.Row(
                                                        row.sourceRowId(), row.data()))
                                .toList());
        return new EquipmentSubRowsSavedRef(
                saved.equipmentId(),
                saved.version(),
                saved.revisionId(),
                saved.revisionNo(),
                saved.rowIds());
    }
}

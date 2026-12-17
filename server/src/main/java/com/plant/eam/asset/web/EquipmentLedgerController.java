package com.plant.eam.asset.web;

import com.plant.eam.asset.api.EquipmentInstallationSummary;
import com.plant.eam.asset.api.EquipmentLedgerRef;
import com.plant.eam.asset.app.EquipmentLedgerQueryService;
import com.plant.eam.common.PageResult;
import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/equipments")
public class EquipmentLedgerController {
    private final EquipmentLedgerQueryService query;

    public EquipmentLedgerController(EquipmentLedgerQueryService query) {
        this.query = query;
    }

    @GetMapping("/ledger")
    @PreAuthorize(
            "hasAuthority('asset:equipment:view') and ((not #history and #locationId == null) or"
                    + " hasAuthority('asset:location:view')) and (#classId == null or"
                    + " hasAuthority('asset:class:view'))")
    @Operation(operationId = "asset_equipment_ledger", summary = "按编码、名称、位号和可见位置/分类子树查询实物，或展开原安装区间")
    public PageResult<EquipmentLedgerRef> ledger(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) UUID locationId,
            @RequestParam(required = false) UUID classId,
            @RequestParam(defaultValue = "false") boolean history,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return query.ledger(q, locationId, classId, history, page, size);
    }

    @GetMapping("/{id}/installations")
    @PreAuthorize("hasAuthority('asset:equipment:view') and hasAuthority('asset:location:view')")
    @Operation(
            operationId = "asset_equipment_installations",
            summary = "按实物及可选安装主键读取可见安装区间；位号为原位置资料现值")
    public PageResult<EquipmentInstallationSummary> installations(
            @PathVariable UUID id,
            @RequestParam(required = false) UUID installationId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return query.installations(id, installationId, page, size);
    }
}

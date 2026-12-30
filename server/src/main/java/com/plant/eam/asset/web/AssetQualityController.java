package com.plant.eam.asset.web;

import com.plant.eam.asset.app.AssetQuality;
import com.plant.eam.asset.app.AssetQuality.*;
import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
public class AssetQualityController {
    private final AssetQuality service;

    public AssetQualityController(AssetQuality service) {
        this.service = service;
    }

    @GetMapping("/api/v1/asset/quality")
    @PreAuthorize(
            "hasAuthority('asset:quality:view') and hasAuthority('asset:equipment:view') and hasAuthority('asset:location:view') and hasAuthority('asset:class:view')")
    @Operation(operationId = "asset_quality_get", summary = "按授权装置和子类汇总完整度并下钻缺项")
    public QualityReport quality(
            @RequestParam(required = false) UUID unitId,
            @RequestParam(required = false) UUID classId,
            @RequestParam(defaultValue = "false") boolean unassigned,
            @RequestParam(defaultValue = "ALL") Metric metric,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.report(unitId, classId, unassigned, metric, page, size);
    }
}

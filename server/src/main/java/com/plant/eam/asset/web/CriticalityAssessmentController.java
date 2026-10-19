package com.plant.eam.asset.web;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.PageResult;
import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/equipments/{id}/criticality")
@PreAuthorize("hasAuthority('asset:criticality:edit')")
public class CriticalityAssessmentController {
    private final CriticalityAssessmentApi assessments;

    public CriticalityAssessmentController(CriticalityAssessmentApi assessments) {
        this.assessments = assessments;
    }

    @GetMapping
    @Operation(operationId = "asset_criticality_history", summary = "按当前设备READ范围分页读取原关键性评估历史")
    public PageResult<CriticalityAssessmentRef> history(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return assessments.history(id, page, size);
    }
}

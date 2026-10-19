package com.plant.eam.ops.web;

import com.plant.eam.ops.api.OpsUsageView;
import com.plant.eam.ops.app.OpsUsageService;
import io.swagger.v3.oas.annotations.Operation;
import java.time.OffsetDateTime;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
class UsageController {
    private final OpsUsageService usage;

    UsageController(OpsUsageService usage) {
        this.usage = usage;
    }

    @GetMapping("/api/v1/ops/usage")
    @PreAuthorize("hasAuthority('ops:usage:view')")
    @Operation(operationId = "ops_usage", summary = "显式时间窗聚合统计；未完成业务指标不伪造零值")
    OpsUsageView usage(@RequestParam OffsetDateTime from, @RequestParam OffsetDateTime to) {
        return usage.usage(from, to);
    }
}

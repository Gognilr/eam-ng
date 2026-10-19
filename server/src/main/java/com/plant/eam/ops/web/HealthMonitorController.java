package com.plant.eam.ops.web;

import com.plant.eam.ops.api.HealthMonitorView;
import com.plant.eam.ops.app.HealthMonitorStatusService;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize("isAuthenticated()")
class HealthMonitorController {
    private final HealthMonitorStatusService service;

    HealthMonitorController(HealthMonitorStatusService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/ops/health-monitor")
    @PreAuthorize("hasAuthority('ops:health:view')")
    @Operation(operationId = "ops_health_monitor", summary = "读取可信本机健康任务摘要及站内告警标记，不代表实机验收")
    HealthMonitorView state() {
        return service.state();
    }
}

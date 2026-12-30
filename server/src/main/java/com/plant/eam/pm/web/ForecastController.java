package com.plant.eam.pm.web;

import com.plant.eam.pm.app.*;
import com.plant.eam.pm.app.ForecastDesk.*;
import com.plant.eam.pm.app.ForecastValidation.*;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/pm/forecasts")
public class ForecastController {
    private final ForecastDesk desk;
    private final ForecastValidation validation;

    public ForecastController(ForecastDesk desk, ForecastValidation validation) {
        this.desk = desk;
        this.validation = validation;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('pm:forecast:view') and hasAuthority('inspection:record:view')")
    @Operation(operationId = "pm_forecast_list", summary = "状态预测预警与历史")
    public ForecastPage list(@RequestParam(required = false) UUID equipment) {
        return desk.list(equipment);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('pm:forecast:view') and hasAuthority('inspection:record:view')")
    @Operation(operationId = "pm_forecast_detail", summary = "趋势、外推与办理结果")
    public ForecastDetail detail(@PathVariable UUID id) {
        return desk.detail(id);
    }

    @PostMapping("/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('pm:forecast:handle') and hasAuthority('pm:forecast:view')")
    @Operation(operationId = "pm_forecast_handle", summary = "转预防工单、停机待办或说明忽略原因")
    public ForecastDetail handle(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestBody @Valid ForecastCommand command) {
        return desk.handle(id, action, command);
    }

    @GetMapping("/backtest")
    @PreAuthorize("hasAuthority('sys:config:edit')")
    @Operation(operationId = "pm_forecast_backtest", summary = "对比历史留出期误报、漏报")
    public Backtest backtest() {
        return validation.preview();
    }

    @PostMapping("/validation")
    @PreAuthorize("hasAuthority('sys:config:edit')")
    @Operation(operationId = "pm_forecast_validation", summary = "复核本次回测依据，开关仍关闭")
    public Backtest confirm(@RequestBody Confirm command) {
        return validation.confirm(command);
    }
}

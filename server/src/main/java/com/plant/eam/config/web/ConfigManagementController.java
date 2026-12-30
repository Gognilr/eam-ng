package com.plant.eam.config.web;

import com.plant.eam.config.api.ConfigParameterView;
import com.plant.eam.config.api.FeatureFlagView;
import com.plant.eam.config.app.ConfigManagementService;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/config")
public class ConfigManagementController {

    private final ConfigManagementService configManagementService;

    public ConfigManagementController(ConfigManagementService configManagementService) {
        this.configManagementService = configManagementService;
    }

    @GetMapping("/params")
    @PreAuthorize("hasAuthority('sys:config:edit')")
    @Operation(operationId = "config_parameter_list", summary = "读取系统参数")
    public List<ConfigParameterView> parameters() {
        return configManagementService.parameters();
    }

    @PutMapping("/params/{code}")
    @PreAuthorize("hasAuthority('sys:config:edit')")
    @Operation(operationId = "config_parameter_update", summary = "修改系统参数")
    public ConfigParameterView updateParameter(
            @PathVariable String code, @RequestBody ParameterValueRequest request) {
        return configManagementService.updateParameter(code, request.value(), request.version());
    }

    @GetMapping("/feature-flags")
    @PreAuthorize("hasAuthority('sys:config:edit')")
    @Operation(operationId = "config_featureFlag_list", summary = "读取功能开关")
    public List<FeatureFlagView> featureFlags() {
        return configManagementService.featureFlags();
    }

    @PutMapping("/feature-flags/{code}")
    @PreAuthorize("hasAuthority('sys:config:edit')")
    @Operation(operationId = "config_featureFlag_update", summary = "修改功能开关")
    public FeatureFlagView updateFeatureFlag(
            @PathVariable String code,
            @jakarta.validation.Valid @RequestBody FeatureFlagRequest request) {
        return configManagementService.updateFeatureFlag(
                code, request.enabled(), request.version());
    }

    public record ParameterValueRequest(String value, Long version) {}

    public record FeatureFlagRequest(
            @jakarta.validation.constraints.NotNull Boolean enabled, Long version) {}

    @GetMapping("/switches")
    @PreAuthorize("hasAuthority('sys:config:edit')")
    @Operation(operationId = "config_switches", summary = "功能开关与当前启用条件")
    public List<com.plant.eam.config.api.SwitchOption> switches() {
        return configManagementService.options();
    }
}

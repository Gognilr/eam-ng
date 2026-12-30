package com.plant.eam.feature.web;

import com.plant.eam.common.api.RequiresModule;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.feature.api.ModuleImpactView;
import com.plant.eam.feature.api.ModuleStateView;
import com.plant.eam.feature.api.ModuleToggleCommand;
import com.plant.eam.feature.api.ModuleToggleLogView;
import com.plant.eam.feature.app.FeatureManagementService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/feature/modules")
@RequiresModule("feature")
public class FeatureModuleController {

    private final FeatureManagementService service;

    public FeatureModuleController(FeatureManagementService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('ops:module:view')")
    public List<ModuleStateView> list() {
        return service.list();
    }

    @GetMapping("/{code}/impact")
    @PreAuthorize("hasAuthority('ops:module:toggle')")
    public ModuleImpactView impact(@PathVariable String code) {
        return service.impact(code);
    }

    @PostMapping("/{code}/actions/enable")
    @PreAuthorize("hasAuthority('ops:module:toggle')")
    public ModuleStateView enable(
            @PathVariable String code,
            @Valid @RequestBody ModuleToggleCommand command,
            Authentication authentication) {
        return service.toggle(code, true, command, operatorId(authentication));
    }

    @PostMapping("/{code}/actions/disable")
    @PreAuthorize("hasAuthority('ops:module:toggle')")
    public ModuleStateView disable(
            @PathVariable String code,
            @Valid @RequestBody ModuleToggleCommand command,
            Authentication authentication) {
        return service.toggle(code, false, command, operatorId(authentication));
    }

    @GetMapping("/{code}/logs")
    @PreAuthorize("hasAuthority('ops:module:view')")
    public List<ModuleToggleLogView> logs(@PathVariable String code) {
        return service.logs(code);
    }

    private static UUID operatorId(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof UserPrincipal user) {
            return user.userId();
        }
        return null;
    }

    @GetMapping("/switches")
    @PreAuthorize("hasAuthority('ops:module:toggle')")
    @io.swagger.v3.oas.annotations.Operation(
            operationId = "feature_switches",
            summary = "可选模块状态与启停影响")
    public List<FeatureManagementService.ModuleOption> switches() {
        return service.options();
    }
}

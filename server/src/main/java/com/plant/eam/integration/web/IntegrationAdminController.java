package com.plant.eam.integration.web;

import com.plant.eam.common.api.RequiresModule;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.integration.api.IntegrationActionCommand;
import com.plant.eam.integration.api.IntegrationConfigCommand;
import com.plant.eam.integration.api.IntegrationConfigView;
import com.plant.eam.integration.api.IntegrationLogView;
import com.plant.eam.integration.api.IntegrationOutboxView;
import com.plant.eam.integration.api.IntegrationReconRunView;
import com.plant.eam.integration.api.IntegrationTestView;
import com.plant.eam.integration.app.IntegrationConfigurationService;
import com.plant.eam.integration.app.IntegrationLogService;
import com.plant.eam.integration.app.IntegrationOutboxService;
import com.plant.eam.integration.app.IntegrationReconciliationService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/integration")
@RequiresModule("integration")
public class IntegrationAdminController {

    private final IntegrationConfigurationService configurationService;
    private final IntegrationOutboxService outboxService;
    private final IntegrationLogService logService;
    private final IntegrationReconciliationService reconciliationService;

    public IntegrationAdminController(
            IntegrationConfigurationService configurationService,
            IntegrationOutboxService outboxService,
            IntegrationLogService logService,
            IntegrationReconciliationService reconciliationService) {
        this.configurationService = configurationService;
        this.outboxService = outboxService;
        this.logService = logService;
        this.reconciliationService = reconciliationService;
    }

    @GetMapping("/configs")
    @PreAuthorize("hasAuthority('ops:integration:view')")
    public List<IntegrationConfigView> configs() {
        return configurationService.list();
    }

    @PutMapping("/configs/{code}")
    @PreAuthorize("hasAuthority('ops:integration:edit')")
    public IntegrationConfigView updateConfig(
            @PathVariable String code,
            @Valid @RequestBody IntegrationConfigCommand command,
            Authentication authentication) {
        return configurationService.save(code, command, operatorId(authentication));
    }

    @PostMapping("/configs/{code}/actions/test")
    @PreAuthorize("hasAuthority('ops:integration:edit')")
    public IntegrationTestView testConnection(@PathVariable String code) {
        return configurationService.test(code);
    }

    @GetMapping("/outbox")
    @PreAuthorize("hasAuthority('ops:integration:view')")
    public List<IntegrationOutboxView> outbox(@RequestParam(required = false) String status) {
        return outboxService.list(status);
    }

    @PostMapping("/outbox/{id}/actions/retry")
    @PreAuthorize("hasAuthority('ops:integration:edit')")
    public ResponseEntity<Void> retryOutbox(
            @PathVariable UUID id,
            @Valid @RequestBody IntegrationActionCommand command,
            Authentication authentication) {
        outboxService.retry(id, command, operatorId(authentication));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/outbox/{id}/actions/abandon")
    @PreAuthorize("hasAuthority('ops:integration:edit')")
    public ResponseEntity<Void> abandonOutbox(
            @PathVariable UUID id,
            @Valid @RequestBody IntegrationActionCommand command,
            Authentication authentication) {
        outboxService.abandon(id, command, operatorId(authentication));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/logs")
    @PreAuthorize("hasAuthority('ops:integration:view')")
    public List<IntegrationLogView> logs(@RequestParam(required = false) String integrationCode) {
        return logService.list(integrationCode);
    }

    @GetMapping("/recon-runs")
    @PreAuthorize("hasAuthority('ops:integration:view')")
    public List<IntegrationReconRunView> reconciliationRuns() {
        return reconciliationService.list();
    }

    @PostMapping("/recon-runs/{id}/actions/resolve")
    @PreAuthorize("hasAuthority('ops:integration:edit')")
    public ResponseEntity<Void> resolveReconciliation(
            @PathVariable UUID id,
            @Valid @RequestBody IntegrationActionCommand command,
            Authentication authentication) {
        reconciliationService.resolve(id, command, operatorId(authentication));
        return ResponseEntity.noContent().build();
    }

    private static UUID operatorId(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof UserPrincipal user) {
            return user.userId();
        }
        return null;
    }

    public record ToggleIntegration(
            @jakarta.validation.constraints.NotNull Boolean enabled,
            @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Min(0)
                    Integer version) {}

    @GetMapping("/switches")
    @PreAuthorize("hasAuthority('ops:integration:edit')")
    @io.swagger.v3.oas.annotations.Operation(
            operationId = "integration_switches",
            summary = "读取集成开关与启停条件")
    public List<IntegrationConfigurationService.IntegrationOption> options() {
        return configurationService.options();
    }

    @PutMapping("/switches/{code}")
    @PreAuthorize("hasAuthority('ops:integration:edit')")
    @io.swagger.v3.oas.annotations.Operation(
            operationId = "integration_switch",
            summary = "按现有参数与档位启停集成")
    public IntegrationConfigurationService.IntegrationOption toggle(
            @PathVariable String code, @Valid @RequestBody ToggleIntegration command) {
        return configurationService.switchState(code, command.enabled(), command.version());
    }
}

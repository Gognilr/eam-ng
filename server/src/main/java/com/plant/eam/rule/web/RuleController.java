package com.plant.eam.rule.web;

import com.plant.eam.common.PageQuery;
import com.plant.eam.common.PageResult;
import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import com.plant.eam.common.module.RuleHitPolicy;
import com.plant.eam.rule.api.Decision;
import com.plant.eam.rule.api.RuleDecisionView;
import com.plant.eam.rule.api.RuleSetDetail;
import com.plant.eam.rule.api.RuleSimulationDifference;
import com.plant.eam.rule.api.RuleSimulationJobView;
import com.plant.eam.rule.api.RuleVersionValidationView;
import com.plant.eam.rule.api.RuleVersionView;
import com.plant.eam.rule.app.RuleManagementService;
import com.plant.eam.rule.app.RuleManagementService.PublishCommand;
import com.plant.eam.rule.app.RuleManagementService.RuleRowCommand;
import com.plant.eam.rule.app.RuleManagementService.UpdateCommand;
import com.plant.eam.rule.app.RuleSimulationService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/rule")
public class RuleController {

    private final RuleManagementService managementService;
    private final RuleSimulationService simulationService;

    public RuleController(
            RuleManagementService managementService, RuleSimulationService simulationService) {
        this.managementService = managementService;
        this.simulationService = simulationService;
    }

    @GetMapping("/types")
    @PreAuthorize("hasAuthority('sys:rule:view')")
    @Operation(operationId = "rule_type_list", summary = "查询规则集类型及目录")
    public List<ModuleRuleSetTypeDef> types() {
        return managementService.types();
    }

    @GetMapping("/sets/{typeCode}")
    @PreAuthorize("hasAuthority('sys:rule:view')")
    @Operation(operationId = "rule_set_get", summary = "查询规则集及版本")
    public RuleSetDetail detail(@PathVariable String typeCode) {
        return managementService.detail(typeCode);
    }

    @PostMapping("/sets/{typeCode}/versions")
    @PreAuthorize("hasAuthority('sys:rule:edit')")
    @Operation(operationId = "rule_version_create", summary = "基于当前版本创建规则草稿")
    public ResponseEntity<RuleVersionView> createVersion(
            @PathVariable String typeCode, @Valid @RequestBody CreateVersionRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(managementService.createDraft(typeCode, request.changeNote()));
    }

    @PutMapping("/versions/{id}")
    @PreAuthorize("hasAuthority('sys:rule:edit')")
    @Operation(operationId = "rule_version_update", summary = "整体保存规则草稿")
    public RuleVersionView updateVersion(
            @PathVariable UUID id, @Valid @RequestBody UpdateRuleVersionRequest request) {
        List<RuleRowCommand> rows =
                request.rows().stream()
                        .map(
                                row ->
                                        new RuleRowCommand(
                                                row.id(),
                                                row.sequence(),
                                                row.name(),
                                                row.condition(),
                                                row.outputs(),
                                                row.enabled(),
                                                row.remark()))
                        .toList();
        return managementService.updateDraft(
                id,
                new UpdateCommand(
                        request.hitPolicy(), rows, request.changeNote(), request.version()));
    }

    @PostMapping("/versions/{id}/actions/validate")
    @PreAuthorize("hasAuthority('sys:rule:edit')")
    @Operation(operationId = "rule_version_validate", summary = "校验规则草稿")
    public RuleVersionValidationView validateVersion(@PathVariable UUID id) {
        return managementService.validateVersion(id);
    }

    @PostMapping("/versions/{id}/actions/simulate")
    @PreAuthorize("hasAuthority('sys:rule:edit')")
    @Operation(operationId = "rule_version_simulate", summary = "单张规则试算")
    public Decision simulate(
            @PathVariable UUID id, @Valid @RequestBody SingleSimulationRequest request) {
        if (request.facts() == null && request.docId() == null) {
            throw new IllegalArgumentException("请提供事实或单据编号");
        }
        if (request.facts() != null && request.docId() != null && !request.facts().isEmpty()) {
            throw new IllegalArgumentException("事实与单据编号只能选一种");
        }
        return managementService.simulate(id, request.facts(), request.docId());
    }

    @PostMapping("/versions/{id}/actions/batch-simulate")
    @PreAuthorize("hasAuthority('sys:rule:edit')")
    @Operation(operationId = "rule_version_batch_simulate", summary = "创建批量规则试算任务")
    public ResponseEntity<RuleSimulationJobView> batchSimulate(@PathVariable UUID id) {
        return ResponseEntity.accepted().body(simulationService.create(id));
    }

    @PostMapping("/versions/{id}/actions/publish")
    @PreAuthorize("hasAuthority('sys:rule:publish')")
    @Operation(operationId = "rule_version_publish", summary = "发布规则集版本")
    public RuleVersionView publish(
            @PathVariable UUID id, @Valid @RequestBody PublishRuleVersionRequest request) {
        return managementService.publish(
                id,
                new PublishCommand(
                        request.effectiveFrom(), request.changeNote(), request.version()));
    }

    @GetMapping("/decisions")
    @PreAuthorize("isAuthenticated()")
    @Operation(operationId = "rule_decision_list", summary = "按单据查看规则决策依据")
    public List<RuleDecisionView> decisions(
            @RequestParam String docType, @RequestParam UUID docId) {
        return managementService.decisions(docType, docId);
    }

    @GetMapping("/simulations/{id}")
    @PreAuthorize("hasAuthority('sys:rule:view')")
    @Operation(operationId = "rule_simulation_get", summary = "查询批量试算任务")
    public RuleSimulationJobView simulation(@PathVariable UUID id) {
        return simulationService.get(id);
    }

    @GetMapping("/simulations/{id}/differences")
    @PreAuthorize("hasAuthority('sys:rule:view')")
    @Operation(operationId = "rule_simulation_differences", summary = "分页查询批量试算差异")
    public PageResult<RuleSimulationDifference> differences(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return simulationService.differences(id, new PageQuery(page, size));
    }

    public record CreateVersionRequest(@Size(max = 500) String changeNote) {}

    public record UpdateRuleVersionRequest(
            @NotNull RuleHitPolicy hitPolicy,
            @NotNull List<@Valid RuleRowRequest> rows,
            @Size(max = 500) String changeNote,
            @NotNull Long version) {}

    public record RuleRowRequest(
            UUID id,
            @NotNull Integer sequence,
            @Size(max = 100) String name,
            @NotNull JsonNode condition,
            @NotNull Map<String, Object> outputs,
            Boolean enabled,
            @Size(max = 300) String remark) {}

    public record SingleSimulationRequest(Map<String, Object> facts, UUID docId) {}

    public record PublishRuleVersionRequest(
            OffsetDateTime effectiveFrom,
            @NotBlank @Size(max = 500) String changeNote,
            @NotNull Long version) {}
}

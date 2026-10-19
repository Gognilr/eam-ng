package com.plant.eam.approval.web;

import com.plant.eam.approval.api.ApprovalFlowApi;
import com.plant.eam.approval.api.ApprovalFlowDefinition;
import com.plant.eam.approval.api.ApprovalFlowDraftView;
import com.plant.eam.approval.api.ApprovalFlowSimulation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/approval/flows")
@Tag(name = "审批流管理")
public class ApprovalFlowController {

    private final ApprovalFlowApi flowApi;

    public ApprovalFlowController(ApprovalFlowApi flowApi) {
        this.flowApi = flowApi;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('sys:flow:view')")
    @Operation(summary = "查询审批流及其当前草稿或发布版本")
    public List<ApprovalFlowDraftView> list() {
        return flowApi.list();
    }

    @GetMapping("/{flowCode}")
    @PreAuthorize("hasAuthority('sys:flow:view')")
    @Operation(summary = "读取审批流当前草稿或发布版本")
    public ApprovalFlowDraftView draft(@PathVariable String flowCode) {
        return flowApi.draft(flowCode);
    }

    @PutMapping("/{flowCode}")
    @PreAuthorize("hasAuthority('sys:flow:edit')")
    @Operation(summary = "保存审批流草稿")
    public ApprovalFlowDraftView saveDraft(
            @PathVariable String flowCode, @Valid @RequestBody SaveDraftRequest request) {
        return flowApi.saveDraft(flowCode, request.definition(), request.expectedVersion());
    }

    @PostMapping("/{flowCode}/actions/publish")
    @PreAuthorize("hasAuthority('sys:flow:publish')")
    @Operation(summary = "发布审批流草稿版本")
    public ApprovalFlowDraftView publish(
            @PathVariable String flowCode, @Valid @RequestBody PublishRequest request) {
        return flowApi.publish(
                flowCode, request.versionId(), request.version(), request.changeNote());
    }

    @PostMapping("/{flowCode}/actions/simulate")
    @PreAuthorize("hasAuthority('sys:flow:edit')")
    @Operation(summary = "试算审批流经过的节点和审批人员")
    public ApprovalFlowSimulation simulate(
            @PathVariable String flowCode, @Valid @RequestBody SimulateRequest request) {
        return flowApi.simulate(
                flowCode, request.docType(), request.applicantUserId(), request.facts());
    }

    public record SaveDraftRequest(
            @NotNull ApprovalFlowDefinition definition, @NotNull Long expectedVersion) {}

    public record PublishRequest(
            @NotNull UUID versionId, @NotNull Long version, @NotBlank String changeNote) {}

    public record SimulateRequest(
            @NotBlank String docType,
            @NotNull UUID applicantUserId,
            @NotNull Map<String, Object> facts) {}
}

package com.plant.eam.approval.web;

import com.plant.eam.approval.api.ApprovalDelegationApi;
import com.plant.eam.approval.api.ApprovalDelegationCommand;
import com.plant.eam.approval.api.ApprovalDelegationView;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;
import java.util.List;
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
@RequestMapping("/api/v1/approval/delegations")
public class ApprovalDelegationController {

    private final ApprovalDelegationApi delegationApi;

    public ApprovalDelegationController(ApprovalDelegationApi delegationApi) {
        this.delegationApi = delegationApi;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "查询我的审批委托")
    public List<ApprovalDelegationView> listMine() {
        return delegationApi.listMine();
    }

    @PostMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "设置审批委托")
    public ApprovalDelegationView create(@Valid @RequestBody CreateDelegationRequest request) {
        return delegationApi.create(request.command());
    }

    @PutMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "更新或取消审批委托")
    public ApprovalDelegationView update(
            @PathVariable UUID id, @Valid @RequestBody UpdateDelegationRequest request) {
        return delegationApi.update(
                id, request.version(), request.command(), Boolean.TRUE.equals(request.cancelled()));
    }

    public record CreateDelegationRequest(
            @NotNull UUID toUserId,
            List<String> docTypes,
            @NotNull OffsetDateTime startAt,
            @NotNull OffsetDateTime endAt,
            String reason) {
        ApprovalDelegationCommand command() {
            return new ApprovalDelegationCommand(toUserId, docTypes, startAt, endAt, reason);
        }
    }

    public record UpdateDelegationRequest(
            @NotNull Long version,
            @NotNull Boolean cancelled,
            UUID toUserId,
            List<String> docTypes,
            OffsetDateTime startAt,
            OffsetDateTime endAt,
            String reason) {
        ApprovalDelegationCommand command() {
            if (cancelled) return null;
            return new ApprovalDelegationCommand(toUserId, docTypes, startAt, endAt, reason);
        }
    }
}

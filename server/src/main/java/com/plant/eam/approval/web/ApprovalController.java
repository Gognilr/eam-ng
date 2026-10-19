package com.plant.eam.approval.web;

import com.plant.eam.approval.api.AddSignPosition;
import com.plant.eam.approval.api.ApprovalQueryApi;
import com.plant.eam.approval.api.ApprovalService;
import com.plant.eam.approval.api.ApprovalTaskView;
import com.plant.eam.iam.api.CurrentUserApi;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/approval")
public class ApprovalController {

    private final ApprovalQueryApi queryApi;
    private final ApprovalService approvalService;
    private final CurrentUserApi currentUserApi;

    public ApprovalController(
            ApprovalQueryApi queryApi,
            ApprovalService approvalService,
            CurrentUserApi currentUserApi) {
        this.queryApi = queryApi;
        this.approvalService = approvalService;
        this.currentUserApi = currentUserApi;
    }

    @GetMapping("/todo")
    @PreAuthorize("isAuthenticated()")
    public TodoPage todo() {
        List<ApprovalTaskView> items = queryApi.todo(currentUserApi.current().id());
        return new TodoPage(items, items.size());
    }

    @GetMapping("/done")
    @PreAuthorize("isAuthenticated()")
    public TodoPage done() {
        List<ApprovalTaskView> items = queryApi.done(currentUserApi.current().id());
        return new TodoPage(items, items.size());
    }

    @GetMapping("/cc")
    @PreAuthorize("isAuthenticated()")
    public CcPage cc() {
        List<com.plant.eam.approval.api.ApprovalCcView> items =
                queryApi.cc(currentUserApi.current().id());
        return new CcPage(items, items.size());
    }

    @GetMapping("/instances")
    @PreAuthorize("isAuthenticated()")
    public java.util.Optional<com.plant.eam.approval.api.ApprovalInstanceView> current(
            @RequestParam String docType, @RequestParam UUID docId, @RequestParam String gateCode) {
        return queryApi.current(docType, docId, gateCode);
    }

    @GetMapping("/instances/{id}")
    @PreAuthorize("isAuthenticated()")
    public com.plant.eam.approval.api.ApprovalInstanceView instance(@PathVariable UUID id) {
        return queryApi.instance(id);
    }

    @GetMapping("/history")
    @PreAuthorize("isAuthenticated()")
    public java.util.List<com.plant.eam.approval.api.ApprovalHistoryItem> history(
            @RequestParam String docType, @RequestParam UUID docId) {
        return queryApi.history(docType, docId);
    }

    @PostMapping("/tasks/{id}/actions/approve")
    @PreAuthorize("isAuthenticated()")
    public ApprovalActionResult approve(
            @PathVariable UUID id, @Valid @RequestBody ApproveRequest request) {
        approvalService.approve(id, request.version(), request.opinion(), request.credential());
        return new ApprovalActionResult(id, "DONE");
    }

    @PostMapping("/tasks/{id}/actions/reject")
    @PreAuthorize("isAuthenticated()")
    public ApprovalActionResult reject(
            @PathVariable UUID id, @Valid @RequestBody RejectRequest request) {
        approvalService.reject(id, request.version(), request.opinion());
        return new ApprovalActionResult(id, "DONE");
    }

    @PostMapping("/tasks/{id}/actions/return")
    @PreAuthorize("isAuthenticated()")
    public ApprovalActionResult returnTo(
            @PathVariable UUID id, @Valid @RequestBody ReturnRequest request) {
        approvalService.returnTo(
                id, request.version(), request.targetNodeCode(), request.opinion());
        return new ApprovalActionResult(id, "DONE");
    }

    @PostMapping("/tasks/{id}/actions/transfer")
    @PreAuthorize("isAuthenticated()")
    public ApprovalActionResult transfer(
            @PathVariable UUID id, @Valid @RequestBody TransferRequest request) {
        approvalService.transfer(id, request.version(), request.toUserId(), request.opinion());
        return new ApprovalActionResult(id, "TRANSFERRED");
    }

    @PostMapping("/tasks/{id}/actions/add-sign")
    @PreAuthorize("isAuthenticated()")
    public ApprovalActionResult addSign(
            @PathVariable UUID id, @Valid @RequestBody AddSignRequest request) {
        approvalService.addSign(
                id, request.version(), request.userIds(), request.position(), request.opinion());
        return new ApprovalActionResult(id, "PENDING");
    }

    @PostMapping("/instances/{id}/actions/withdraw")
    @PreAuthorize("isAuthenticated()")
    public ApprovalActionResult withdraw(@PathVariable UUID id) {
        approvalService.withdraw(id);
        return new ApprovalActionResult(id, "WITHDRAWN");
    }

    @PostMapping("/instances/{id}/actions/urge")
    @PreAuthorize("isAuthenticated()")
    public ApprovalActionResult urge(@PathVariable UUID id) {
        approvalService.urge(id);
        return new ApprovalActionResult(id, "RUNNING");
    }

    public record ApproveRequest(
            @NotNull Long version, @NotBlank String opinion, String credential) {}

    public record RejectRequest(@NotNull Long version, @NotBlank String opinion) {}

    public record ReturnRequest(
            @NotNull Long version, @NotBlank String targetNodeCode, @NotBlank String opinion) {}

    public record TransferRequest(
            @NotNull Long version, @NotNull UUID toUserId, @NotBlank String opinion) {}

    public record AddSignRequest(
            @NotNull Long version,
            @NotEmpty List<UUID> userIds,
            @NotNull AddSignPosition position,
            @NotBlank String opinion) {}

    public record TodoPage(List<ApprovalTaskView> items, long total) {}

    public record CcPage(List<com.plant.eam.approval.api.ApprovalCcView> items, long total) {}

    public record ApprovalActionResult(UUID taskId, String status) {}
}

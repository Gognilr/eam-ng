package com.plant.eam.approval.web;

import com.plant.eam.approval.api.ApprovalQueryApi;
import com.plant.eam.approval.api.ApprovalService;
import com.plant.eam.approval.api.ApprovalTaskView;
import com.plant.eam.iam.api.CurrentUserApi;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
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

    @PostMapping("/tasks/{id}/actions/approve")
    @PreAuthorize("isAuthenticated()")
    public ApprovalActionResult approve(
            @PathVariable UUID id, @Valid @RequestBody ApproveRequest request) {
        approvalService.approve(id, request.version(), request.opinion());
        return new ApprovalActionResult(id, "DONE");
    }

    public record ApproveRequest(@NotNull Long version, @NotBlank String opinion) {}

    public record TodoPage(List<ApprovalTaskView> items, long total) {}

    public record ApprovalActionResult(UUID taskId, String status) {}
}

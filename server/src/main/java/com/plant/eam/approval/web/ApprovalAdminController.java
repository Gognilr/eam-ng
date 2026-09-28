package com.plant.eam.approval.web;

import com.plant.eam.approval.api.ApprovalAdminApi;
import com.plant.eam.approval.api.ApprovalStuckTaskView;
import com.plant.eam.iam.api.UserOptionRef;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@RequestMapping("/api/v1/approval/admin")
@Tag(name = "审批管理")
public class ApprovalAdminController {

    private final ApprovalAdminApi adminApi;

    public ApprovalAdminController(ApprovalAdminApi adminApi) {
        this.adminApi = adminApi;
    }

    @GetMapping("/users/options")
    @PreAuthorize("hasAuthority('sys:flow:view')")
    @Operation(summary = "查询审批流配置可选的活动账号")
    public List<UserOptionRef> userOptions() {
        return adminApi.userOptions();
    }

    @GetMapping("/stuck")
    @PreAuthorize("hasAuthority('sys:flow:edit')")
    public List<ApprovalStuckTaskView> stuckTasks() {
        return adminApi.stuckTasks();
    }

    @PostMapping("/tasks/{id}/actions/reassign")
    @PreAuthorize("hasAuthority('sys:flow:admin')")
    public void reassign(@PathVariable UUID id, @Valid @RequestBody ReassignRequest request) {
        adminApi.reassign(id, request.version(), request.toUserId(), request.reason());
    }

    public record ReassignRequest(
            @NotNull Long version, @NotNull UUID toUserId, @NotBlank String reason) {}
}

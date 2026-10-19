package com.plant.eam.ops.web;

import com.plant.eam.config.api.ConfigParameterView;
import com.plant.eam.ops.api.CurrentMaintenanceNoticeResponse;
import com.plant.eam.ops.api.MaintenanceNoticeActionRequest;
import com.plant.eam.ops.api.MaintenanceNoticeCreateRequest;
import com.plant.eam.ops.api.MaintenanceNoticeCreateResponse;
import com.plant.eam.ops.api.MaintenanceNoticeView;
import com.plant.eam.ops.api.MinimumAppVersionRequest;
import com.plant.eam.ops.app.MaintenanceNoticeService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize("isAuthenticated()")
class MaintenanceNoticeController {

    private final MaintenanceNoticeService notices;

    MaintenanceNoticeController(MaintenanceNoticeService notices) {
        this.notices = notices;
    }

    @PostMapping("/api/v1/ops/maintenance-notices")
    @PreAuthorize("hasAuthority('ops:maintenance:manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "ops_maintenance_notice_publish", summary = "发布系统维护公告")
    MaintenanceNoticeCreateResponse publish(
            @Valid @RequestBody MaintenanceNoticeCreateRequest request) {
        return notices.publish(request);
    }

    @GetMapping("/api/v1/ops/maintenance-notices/current")
    @Operation(operationId = "ops_maintenance_notice_current", summary = "读取当前系统维护公告")
    CurrentMaintenanceNoticeResponse current() {
        return notices.current();
    }

    @GetMapping("/mapi/v1/ops/maintenance-notices/current")
    @Operation(operationId = "mobile_ops_maintenance_notice_current", summary = "移动终端读取维护公告")
    CurrentMaintenanceNoticeResponse mobileCurrent() {
        return notices.current();
    }

    @PostMapping("/api/v1/ops/maintenance-notices/{id}/actions/start")
    @PreAuthorize("hasAuthority('ops:maintenance:manage')")
    @Operation(operationId = "ops_maintenance_notice_start", summary = "封闭写入并进入维护")
    MaintenanceNoticeView start(
            @PathVariable UUID id, @Valid @RequestBody MaintenanceNoticeActionRequest request) {
        return notices.start(id, request);
    }

    @PostMapping("/api/v1/ops/maintenance-notices/{id}/actions/cancel")
    @PreAuthorize("hasAuthority('ops:maintenance:manage')")
    @Operation(operationId = "ops_maintenance_notice_cancel", summary = "取消尚未开始的维护公告")
    MaintenanceNoticeView cancel(
            @PathVariable UUID id, @Valid @RequestBody MaintenanceNoticeActionRequest request) {
        return notices.cancel(id, request);
    }

    @PostMapping("/api/v1/ops/maintenance-notices/{id}/actions/complete")
    @PreAuthorize("hasAuthority('ops:maintenance:manage')")
    @Operation(operationId = "ops_maintenance_notice_complete", summary = "完成验收并解除维护闸门")
    MaintenanceNoticeView complete(
            @PathVariable UUID id, @Valid @RequestBody MaintenanceNoticeActionRequest request) {
        return notices.complete(id, request);
    }

    @PostMapping("/api/v1/ops/maintenance-notices/{id}/actions/min-app-version")
    @PreAuthorize("hasAuthority('ops:maintenance:min-app-version')")
    @Operation(operationId = "ops_maintenance_min_app_version", summary = "维护期间仅提高最低 App 版本并保留审计")
    ConfigParameterView minimumVersion(
            @PathVariable UUID id, @Valid @RequestBody MinimumAppVersionRequest request) {
        return notices.raiseMinimumAppVersion(id, request);
    }

    @GetMapping("/api/v1/ops/maintenance-notices/min-app-version")
    @PreAuthorize("hasAuthority('ops:maintenance:min-app-version')")
    @Operation(
            operationId = "ops_maintenance_min_app_version_current",
            summary = "停服前读取当前最低 App 版本")
    MinimumVersionValue minimumVersion() {
        return new MinimumVersionValue(notices.currentMinimumAppVersion());
    }

    record MinimumVersionValue(String value) {}
}

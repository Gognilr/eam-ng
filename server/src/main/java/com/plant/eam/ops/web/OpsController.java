package com.plant.eam.ops.web;

import com.plant.eam.ops.api.*;
import com.plant.eam.ops.app.*;
import com.plant.eam.schedule.api.ScheduleOperationsApi;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/ops")
@PreAuthorize("isAuthenticated()")
class OpsController {
    private final OpsHealthService health;
    private final BackupStatusService backups;
    private final ReleaseService releases;
    private final ScheduleOperationsApi jobs;
    private final MigrationSnapshotQueryService migrations;

    OpsController(
            OpsHealthService health,
            BackupStatusService backups,
            ReleaseService releases,
            ScheduleOperationsApi jobs,
            MigrationSnapshotQueryService migrations) {
        this.health = health;
        this.backups = backups;
        this.releases = releases;
        this.jobs = jobs;
        this.migrations = migrations;
    }

    @GetMapping("/health")
    @PreAuthorize("hasAuthority('ops:health:view')")
    @Operation(operationId = "ops_health", summary = "实时读取安全健康与模块摘要")
    OpsHealthView health() {
        return health.health();
    }

    @GetMapping("/backups")
    @PreAuthorize("hasAuthority('ops:backup:view')")
    @Operation(operationId = "ops_backups", summary = "读取备份状态记录及告警，不代表恢复验收")
    BackupsView backups(@RequestParam(defaultValue = "100") int limit) {
        return new BackupsView(backups.state(), backups.runs(limit));
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "OpsBackupsView")
    record BackupsView(BackupState state, List<BackupRunView> runs) {}

    @GetMapping("/releases")
    @PreAuthorize("hasAuthority('ops:health:view')")
    @Operation(operationId = "ops_releases", summary = "读取启动发布版本的只追加历史")
    List<ReleaseView> releases(@RequestParam(defaultValue = "100") int limit) {
        return releases.list(limit);
    }

    @GetMapping("/migrations")
    @PreAuthorize("hasAuthority('ops:migration:view')")
    @Operation(operationId = "ops_migrations", summary = "读取运行制品与已应用迁移的启动验收快照")
    MigrationSnapshotView migrations() {
        return migrations.snapshot();
    }

    @GetMapping("/jobs")
    @PreAuthorize("hasAuthority('ops:job:view')")
    @Operation(operationId = "ops_jobs", summary = "定时任务及最近执行，服务器返回可用动作")
    List<ScheduleOperationsApi.Job> jobs() {
        return jobs.jobs();
    }

    @PostMapping("/jobs/{code}/actions/run")
    @PreAuthorize("hasAuthority('ops:job:run')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(operationId = "ops_job_run", summary = "手动重排已有周期实例，不制造一次性参数")
    RunRequest run(@PathVariable String code) {
        return new RunRequest(jobs.requestRun(code));
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "OpsRunAccepted")
    record RunRequest(UUID id) {}
}

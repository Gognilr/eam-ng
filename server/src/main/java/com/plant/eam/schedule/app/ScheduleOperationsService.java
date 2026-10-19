package com.plant.eam.schedule.app;

import com.github.kagkarlsson.scheduler.Scheduler;
import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskInstanceId;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.schedule.api.ScheduleOperationsApi;
import com.plant.eam.schedule.domain.ScheduleErrors;
import java.time.*;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ScheduleOperationsService implements ScheduleOperationsApi {
    private final ObjectProvider<ScheduleTaskCatalog> catalog;
    private final Scheduler scheduler;
    private final MaintenanceGate maintenanceGate;
    private final ScheduleJobLogService logs;
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    private final AuthorityProvider authority;
    private final ModuleStatusApi modules;
    private final AuditApi audit;
    private final Clock clock;
    private final Ids ids;

    public ScheduleOperationsService(
            ObjectProvider<ScheduleTaskCatalog> catalog,
            Scheduler scheduler,
            MaintenanceGate maintenanceGate,
            ScheduleJobLogService logs,
            JdbcTemplate jdbc,
            DataSource dataSource,
            AuthorityProvider authority,
            ModuleStatusApi modules,
            AuditApi audit,
            Clock clock,
            Ids ids) {
        this.catalog = catalog;
        this.scheduler = scheduler;
        this.maintenanceGate = maintenanceGate;
        this.logs = logs;
        this.jdbc = jdbc;
        this.dataSource = dataSource;
        this.authority = authority;
        this.modules = modules;
        this.audit = audit;
        this.clock = clock;
        this.ids = ids;
    }

    @Override
    public void pauseForMaintenance() {
        scheduler.pause();
    }

    @Override
    public void resumeAfterMaintenance() {
        scheduler.resume();
    }

    @Transactional(readOnly = true)
    public List<Job> jobs() {
        UUID actor = require("ops:job:view");
        var tasks = catalog.getObject();
        boolean canRun = authority.snapshot(actor).permissions().contains("ops:job:run");
        var client = client();
        var result =
                tasks.codes().stream()
                        .map(
                                code -> {
                                    boolean enabled = modules.isEnabled(tasks.ownerOf(code));
                                    boolean oneTime = tasks.isOneTime(code);
                                    var execution =
                                            client.getScheduledExecution(
                                                    TaskInstanceId.of(code, "recurring"));
                                    boolean pending =
                                            jdbc.queryForObject(
                                                            "select count(*) from sys.sch_manual_request where job_code=? and status='PENDING'",
                                                            Integer.class,
                                                            code)
                                                    > 0;
                                    boolean runnable =
                                            canRun
                                                    && maintenanceGate.isOpen()
                                                    && enabled
                                                    && !oneTime
                                                    && !pending
                                                    && execution.isPresent()
                                                    && !execution.get().isPicked();
                                    return new Job(
                                            code,
                                            tasks.ownerOf(code),
                                            enabled,
                                            oneTime,
                                            logs.list(code, 10),
                                            runnable ? List.of("run") : List.of());
                                })
                        .toList();
        // Q-410：长查询后复核身份/当前权限，只移除失效动作，不凭旧实例增加动作。
        if (!actor.equals(require("ops:job:view")))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        boolean canStillRun =
                authority.snapshot(actor).permissions().contains("ops:job:run")
                        && maintenanceGate.isOpen();
        if (canStillRun) return result;
        return result.stream()
                .map(
                        job ->
                                new Job(
                                        job.code(),
                                        job.ownerModule(),
                                        job.enabled(),
                                        job.oneTime(),
                                        job.recentExecutions(),
                                        List.of()))
                .toList();
    }

    @Transactional
    public UUID requestRun(String code) {
        UUID actor = require("ops:job:run");
        var tasks = catalog.getObject();
        String owner = tasks.ownerOf(code);
        if (owner == null) throw new BizException(ScheduleErrors.JOB_NOT_FOUND);
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                "schedule.manual." + code);
        if (tasks.isOneTime(code)
                || !modules.isEnabled(owner)
                || jdbc.queryForObject(
                                "select count(*) from sys.sch_manual_request where job_code=? and status='PENDING'",
                                Integer.class,
                                code)
                        > 0) throw new BizException(ScheduleErrors.JOB_NOT_RUNNABLE);
        var client = client();
        var instance = TaskInstanceId.of(code, "recurring");
        var execution = client.getScheduledExecution(instance);
        if (execution.isEmpty() || execution.get().isPicked())
            throw new BizException(ScheduleErrors.JOB_NOT_RUNNABLE);
        UUID id = ids.newId();
        jdbc.update(
                "insert into sys.sch_manual_request(id,created_at,created_by,job_code,actor_id)values(?,?,?,?,?)",
                id,
                OffsetDateTime.now(clock),
                actor,
                code,
                actor);
        if (!client.reschedule(instance, clock.instant()))
            throw new BizException(ScheduleErrors.JOB_NOT_RUNNABLE);
        audit.log(
                new AuditCommand(
                        "OPERATION",
                        "schedule.job.run",
                        "schedule",
                        null,
                        null,
                        actor,
                        null,
                        "手动排期已登记周期任务",
                        Map.of("jobCode", code, "requestId", id)));
        return id;
    }

    private SchedulerClient client() {
        return SchedulerClient.Builder.create(
                        new TransactionAwareDataSourceProxy(dataSource),
                        catalog.getObject().tasks())
                .tableName("sys.scheduled_tasks")
                .build();
    }

    private UUID require(String permission) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal actor))
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        if (!authority.snapshot(actor.userId()).permissions().contains(permission))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return actor.userId();
    }
}

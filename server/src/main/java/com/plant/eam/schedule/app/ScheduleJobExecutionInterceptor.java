package com.plant.eam.schedule.app;

import com.github.kagkarlsson.scheduler.event.ExecutionChain;
import com.github.kagkarlsson.scheduler.event.ExecutionInterceptor;
import com.github.kagkarlsson.scheduler.task.CompletionHandler;
import com.github.kagkarlsson.scheduler.task.ExecutionComplete;
import com.github.kagkarlsson.scheduler.task.ExecutionContext;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.common.security.MaintenanceGate;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class ScheduleJobExecutionInterceptor implements ExecutionInterceptor {

    private final ScheduleTaskCatalog catalog;
    private final ScheduleJobLogService logs;
    private final ModuleStatusApi moduleStatusApi;
    private final Clock clock;
    private final ManualJobClaims claims;
    private final MaintenanceGate maintenanceGate;

    public ScheduleJobExecutionInterceptor(
            ScheduleTaskCatalog catalog,
            ScheduleJobLogService logs,
            ModuleStatusApi moduleStatusApi,
            Clock clock,
            ManualJobClaims claims,
            MaintenanceGate maintenanceGate) {
        this.catalog = catalog;
        this.logs = logs;
        this.moduleStatusApi = moduleStatusApi;
        this.clock = clock;
        this.claims = claims;
        this.maintenanceGate = maintenanceGate;
    }

    @Override
    @SuppressWarnings({"rawtypes", "unchecked"})
    public CompletionHandler<?> execute(
            TaskInstance<?> taskInstance, ExecutionContext context, ExecutionChain chain) {
        MaintenanceGate.Admission admission;
        try {
            admission = maintenanceGate.awaitScheduledAdmission();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("维护闸门等待任务恢复时被中断", exception);
        }
        try {
            return executeAdmitted(taskInstance, context, chain, admission);
        } catch (RuntimeException | Error exception) {
            admission.close();
            throw exception;
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private CompletionHandler<?> executeAdmitted(
            TaskInstance<?> taskInstance,
            ExecutionContext context,
            ExecutionChain chain,
            MaintenanceGate.Admission admission) {
        String jobCode = taskInstance.getTaskName();
        String ownerModule = catalog.ownerOf(jobCode);
        if (ownerModule == null) {
            throw new IllegalStateException("未登记的定时任务：" + jobCode);
        }
        var claim = claims.startExecution(jobCode, "recurring".equals(taskInstance.getId()));
        UUID logId = claim.logId();
        if (!moduleStatusApi.isEnabled(ownerModule) || !claim.allowed()) {
            return skippedHandler(
                    logId,
                    jobCode,
                    taskInstance,
                    context,
                    claim.allowed() ? "所属模块已停用" : "手动请求人的权限已失效",
                    admission);
        }
        try {
            CompletionHandler downstream = chain.proceed(taskInstance, context);
            return (completion, operations) -> {
                try {
                    downstream.complete(completion, operations);
                } finally {
                    boolean success = completion.getResult() == ExecutionComplete.Result.OK;
                    // Q-401：日志失败仍释放已结束任务的维护准入，异常继续传播。
                    try {
                        logs.finish(
                                logId,
                                success ? "OK" : "FAILED",
                                null,
                                success ? null : "定时任务执行失败");
                    } finally {
                        admission.close();
                    }
                }
            };
        } catch (RuntimeException exception) {
            try {
                logs.finish(logId, "FAILED", null, "定时任务执行失败");
            } catch (RuntimeException | Error logFailure) {
                // Q-401：日志写入失败不覆盖原任务失败，维护准入仍由finally释放。
                if (logFailure != exception) exception.addSuppressed(logFailure);
            } finally {
                admission.close();
            }
            throw exception;
        }
    }

    private CompletionHandler<?> skippedHandler(
            UUID logId,
            String jobCode,
            TaskInstance<?> taskInstance,
            ExecutionContext context,
            String reason,
            MaintenanceGate.Admission admission) {
        Instant skippedAt = clock.instant();
        return (completion, operations) -> {
            try {
                Instant next =
                        catalog.task(jobCode)
                                .schedulableInstance(taskInstance.getId())
                                .getNextExecutionTime(skippedAt);
                ExecutionComplete skipped =
                        ExecutionComplete.success(context.getExecution(), skippedAt, skippedAt);
                if (next == null) {
                    operations.remove();
                } else {
                    operations.reschedule(skipped, next);
                }
                logs.finish(logId, "SKIPPED", null, reason);
            } finally {
                admission.close();
            }
        };
    }
}

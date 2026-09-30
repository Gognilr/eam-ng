package com.plant.eam.schedule.app;

import com.github.kagkarlsson.scheduler.event.ExecutionChain;
import com.github.kagkarlsson.scheduler.event.ExecutionInterceptor;
import com.github.kagkarlsson.scheduler.task.CompletionHandler;
import com.github.kagkarlsson.scheduler.task.ExecutionComplete;
import com.github.kagkarlsson.scheduler.task.ExecutionContext;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import com.plant.eam.common.api.ModuleStatusApi;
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

    public ScheduleJobExecutionInterceptor(
            ScheduleTaskCatalog catalog,
            ScheduleJobLogService logs,
            ModuleStatusApi moduleStatusApi,
            Clock clock,
            ManualJobClaims claims) {
        this.catalog = catalog;
        this.logs = logs;
        this.moduleStatusApi = moduleStatusApi;
        this.clock = clock;
        this.claims = claims;
    }

    @Override
    @SuppressWarnings({"rawtypes", "unchecked"})
    public CompletionHandler<?> execute(
            TaskInstance<?> taskInstance, ExecutionContext context, ExecutionChain chain) {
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
                    claim.allowed() ? "所属模块已停用" : "手动请求人的权限已失效");
        }
        try {
            CompletionHandler downstream = chain.proceed(taskInstance, context);
            return (completion, operations) -> {
                try {
                    downstream.complete(completion, operations);
                } finally {
                    boolean success = completion.getResult() == ExecutionComplete.Result.OK;
                    logs.finish(
                            logId, success ? "OK" : "FAILED", null, success ? null : "定时任务执行失败");
                }
            };
        } catch (RuntimeException exception) {
            logs.finish(logId, "FAILED", null, "定时任务执行失败");
            throw exception;
        }
    }

    private CompletionHandler<?> skippedHandler(
            UUID logId,
            String jobCode,
            TaskInstance<?> taskInstance,
            ExecutionContext context,
            String reason) {
        Instant skippedAt = clock.instant();
        return (completion, operations) -> {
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
        };
    }
}

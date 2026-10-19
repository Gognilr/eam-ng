package com.plant.eam.schedule.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.github.kagkarlsson.scheduler.event.ExecutionChain;
import com.github.kagkarlsson.scheduler.task.CompletionHandler;
import com.github.kagkarlsson.scheduler.task.ExecutionComplete;
import com.github.kagkarlsson.scheduler.task.ExecutionContext;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.ops.app.OpsMaintenanceGate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

@SuppressWarnings({"rawtypes", "unchecked"})
class ScheduleJobExecutionAdmissionTest {
    private final ScheduleTaskCatalog catalog = mock(ScheduleTaskCatalog.class);
    private final ScheduleJobLogService logs = mock(ScheduleJobLogService.class);
    private final ModuleStatusApi modules = mock(ModuleStatusApi.class);
    private final ManualJobClaims claims = mock(ManualJobClaims.class);
    private final OpsMaintenanceGate gate = new OpsMaintenanceGate(mock(JdbcTemplate.class));
    private final ExecutionChain chain = mock(ExecutionChain.class);
    private final ExecutionContext context = mock(ExecutionContext.class);
    private final TaskInstance<Object> task = new TaskInstance<>("fixture.job", "recurring");
    private final UUID logId = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final ScheduleJobExecutionInterceptor interceptor =
            new ScheduleJobExecutionInterceptor(
                    catalog,
                    logs,
                    modules,
                    Clock.fixed(Instant.parse("2026-10-06T00:00:00Z"), ZoneOffset.UTC),
                    claims,
                    gate);

    @BeforeEach
    void prepare() {
        gate.open();
        when(catalog.ownerOf("fixture.job")).thenReturn("ops");
        when(modules.isEnabled("ops")).thenReturn(true);
        when(claims.startExecution("fixture.job", true))
                .thenReturn(new ManualJobClaims.StartedExecution(logId, true));
    }

    @Test
    @DisplayName("Q-401 同步任务与失败日志双失败保留原异常和suppressed且释放准入")
    void synchronousDoubleFailurePreservesOriginal() {
        var taskFailure = new IllegalStateException("测试任务失败");
        var logFailure = new IllegalArgumentException("测试日志失败");
        when(chain.proceed(task, context)).thenThrow(taskFailure);
        doThrow(logFailure).when(logs).finish(logId, "FAILED", null, "定时任务执行失败");
        assertThatThrownBy(() -> interceptor.execute(task, context, chain)).isSameAs(taskFailure);
        assertThat(taskFailure.getSuppressed()).containsExactly(logFailure);
        assertDrained();
    }

    @Test
    @DisplayName("Q-401 同一异常不能自抑制，日志失败也不能替换原任务异常")
    void sameFailureAvoidsSelfSuppression() {
        var failure = new IllegalStateException("测试共享失败");
        when(chain.proceed(task, context)).thenThrow(failure);
        doThrow(failure).when(logs).finish(logId, "FAILED", null, "定时任务执行失败");
        assertThatThrownBy(() -> interceptor.execute(task, context, chain)).isSameAs(failure);
        assertThat(failure.getSuppressed()).isEmpty();
        assertDrained();
    }

    @Test
    @DisplayName("Q-401 同步Error释放准入并保持原Error")
    void synchronousErrorReleasesAdmission() {
        var failure = new AssertionError("测试任务错误");
        when(chain.proceed(task, context)).thenThrow(failure);
        assertThatThrownBy(() -> interceptor.execute(task, context, chain)).isSameAs(failure);
        assertDrained();
    }

    @Test
    @DisplayName("Q-401 完成回调日志失败仍释放准入并传播失败")
    void completionLogFailureReleasesAdmission() {
        var downstream = mock(CompletionHandler.class);
        doReturn(downstream).when(chain).proceed(task, context);
        CompletionHandler handler = interceptor.execute(task, context, chain);
        assertThat(gate.beginDraining()).isTrue();
        assertThatThrownBy(gate::activate).isInstanceOf(IllegalStateException.class);
        var completion = mock(ExecutionComplete.class);
        when(completion.getResult()).thenReturn(ExecutionComplete.Result.OK);
        var failure = new IllegalStateException("测试完成日志失败");
        doThrow(failure).when(logs).finish(logId, "OK", null, null);
        assertThatThrownBy(() -> handler.complete(completion, null)).isSameAs(failure);
        verify(downstream).complete(completion, null);
        gate.activate();
    }

    @Test
    @DisplayName("Q-401 下游完成失败而日志正常仍释放准入并保留失败")
    void downstreamCompletionFailureReleasesAdmission() {
        var downstream = mock(CompletionHandler.class);
        doReturn(downstream).when(chain).proceed(task, context);
        CompletionHandler handler = interceptor.execute(task, context, chain);
        var completion = mock(ExecutionComplete.class);
        when(completion.getResult()).thenReturn(ExecutionComplete.Result.OK);
        var failure = new IllegalStateException("测试下游失败");
        doThrow(failure).when(downstream).complete(completion, null);
        assertThatThrownBy(() -> handler.complete(completion, null)).isSameAs(failure);
        verify(logs).finish(logId, "OK", null, null);
        assertDrained();
    }

    private void assertDrained() {
        assertThat(gate.beginDraining()).isTrue();
        gate.activate();
        assertThat(gate.isOpen()).isFalse();
    }
}

package com.plant.eam.schedule.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.event.ExecutionChain;
import com.github.kagkarlsson.scheduler.task.CompletionHandler;
import com.github.kagkarlsson.scheduler.task.Execution;
import com.github.kagkarlsson.scheduler.task.ExecutionComplete;
import com.github.kagkarlsson.scheduler.task.ExecutionContext;
import com.github.kagkarlsson.scheduler.task.ExecutionOperations;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.plant.eam.feature.api.ModuleStateView;
import com.plant.eam.feature.api.ModuleToggleCommand;
import com.plant.eam.feature.app.FeatureManagementService;
import com.plant.eam.schedule.app.ScheduleJobExecutionInterceptor;
import com.plant.eam.schedule.support.ScheduleTestConfiguration;
import com.plant.eam.schedule.support.ScheduleTestConfiguration.ScheduleScenarioFixtures;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@DemoIntegrationTest
@Import(ScheduleTestConfiguration.class)
@org.springframework.test.context.bean.override.mockito.MockitoBean(
        types = com.plant.eam.schedule.spi.RuntimeProvider.class,
        enforceOverride = true,
        reset = org.springframework.test.context.bean.override.mockito.MockReset.NONE)
class AC_SCHEDULE_002_ModuleJobRegistryTest extends DemoScenarioSupport {

    @Autowired private ScheduleJobExecutionInterceptor interceptor;
    @Autowired private FeatureManagementService featureManagementService;
    @Autowired private ScheduleScenarioFixtures fixtures;
    @Autowired private List<RecurringTask<?>> recurring;

    @Test
    @DisplayName("AC-SCHEDULE-002 九项业务周期任务以所属模块的登记编码各接入一次")
    void registeredBusinessJobsAreRecurring() {
        assertThat(recurring)
                .extracting(task -> task.getName())
                .containsOnlyOnce(
                        "hazard.act-ranking",
                        "hazard.deadline-check",
                        "moc.emergency-overdue",
                        "moc.temporary-expiry",
                        "project.milestone-check",
                        "report.manual-reminder",
                        "report.monthly-draft",
                        "report.nightly",
                        "submission.due");
    }

    @Test
    @DisplayName("AC-SCHEDULE-002 已登记任务写入执行记录，所属模块停用时跳过并重新排期")
    @SuppressWarnings({"rawtypes", "unchecked"})
    void disabledOwnerSkipsRegisteredTask() {
        fixtures.taskRuns().set(0);
        UUID operatorId = createDemoUsers().authorUserId();
        ModuleStateView state = moduleState();
        if (!state.enabled()) {
            featureManagementService.toggle(
                    "schedule-test",
                    true,
                    new ModuleToggleCommand("验收启用任务所属模块", state.version()),
                    operatorId);
        }

        Instant now = clock.instant();
        TaskInstance<?> taskInstance =
                new TaskInstance<>("schedule-test.disabled-probe", "schedule-acceptance");
        ExecutionContext context = mock(ExecutionContext.class);
        org.mockito.Mockito.when(context.getExecution())
                .thenReturn(new Execution(now, taskInstance));
        ExecutionChain chain = mock(ExecutionChain.class);
        ExecutionOperations operations = mock(ExecutionOperations.class);
        when(chain.proceed(taskInstance, context))
                .thenAnswer(
                        invocation -> {
                            fixtures.taskRuns().incrementAndGet();
                            return (CompletionHandler<?>) (completion, schedulerOperations) -> {};
                        });

        CompletionHandler enabledHandler = interceptor.execute(taskInstance, context, chain);
        enabledHandler.complete(ExecutionComplete.simulatedSuccess(now), operations);

        verify(chain).proceed(taskInstance, context);
        assertThat(fixtures.taskRuns()).hasValue(1);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select status from sys.sch_job_log where job_code = 'schedule-test.disabled-probe' order by started_at desc limit 1",
                                String.class))
                .isEqualTo("OK");
        org.mockito.Mockito.clearInvocations(chain);

        ModuleStateView enabled = moduleState();
        featureManagementService.toggle(
                "schedule-test",
                false,
                new ModuleToggleCommand("验收停用任务所属模块", enabled.version()),
                operatorId);
        fixtures.taskRuns().set(0);

        CompletionHandler skippedHandler = interceptor.execute(taskInstance, context, chain);
        skippedHandler.complete(ExecutionComplete.simulatedSuccess(now), operations);

        verify(chain, never()).proceed(any(), any());
        verify(operations).reschedule(any(ExecutionComplete.class), any(Instant.class));
        assertThat(fixtures.taskRuns()).hasValue(0);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select status from sys.sch_job_log where job_code = 'schedule-test.disabled-probe' order by started_at desc limit 1",
                                String.class))
                .isEqualTo("SKIPPED");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.sch_job_log where job_code = 'schedule-test.disabled-probe' and status = 'SKIPPED' and message = '所属模块已停用'",
                                Integer.class))
                .isGreaterThanOrEqualTo(1);

        ModuleStateView disabled = moduleState();
        featureManagementService.toggle(
                "schedule-test",
                true,
                new ModuleToggleCommand("验收恢复任务所属模块", disabled.version()),
                operatorId);
    }

    private ModuleStateView moduleState() {
        return featureManagementService.list().stream()
                .filter(module -> module.code().equals("schedule-test"))
                .findFirst()
                .orElseThrow();
    }
}

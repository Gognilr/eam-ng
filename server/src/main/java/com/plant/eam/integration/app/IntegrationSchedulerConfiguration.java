package com.plant.eam.integration.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class IntegrationSchedulerConfiguration {

    @Bean
    RecurringTask<Void> integrationDeliverTask(IntegrationOutboxService service) {
        return Tasks.recurring("integration.deliver", Schedules.fixedDelay(Duration.ofSeconds(5)))
                .execute((instance, context) -> service.deliverPending());
    }

    @Bean
    RecurringTask<Void> integrationProbeTask(IntegrationProbeService service) {
        return Tasks.recurring("integration.probe", Schedules.fixedDelay(Duration.ofMinutes(5)))
                .execute((instance, context) -> service.probeDownIntegrations());
    }

    @Bean
    RecurringTask<Void> integrationReconcileTask(IntegrationReconciliationService service) {
        return Tasks.recurring(
                        "integration.reconcile",
                        Schedules.daily(ZoneId.of("Asia/Shanghai"), LocalTime.of(3, 0)))
                .execute((instance, context) -> service.runScheduled());
    }
}

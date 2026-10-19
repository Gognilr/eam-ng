package com.plant.eam.approval.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class ApprovalSchedulerConfiguration {

    @Bean
    RecurringTask<Void> approvalTaskTimeoutTask(ApprovalServiceImpl service) {
        return Tasks.recurring(
                        "approval.task-timeout", Schedules.fixedDelay(Duration.ofMinutes(10)))
                .execute((instance, context) -> service.publishOverdueTasks());
    }

    @Bean
    RecurringTask<Void> approvalDelegationExpiryTask(ApprovalServiceImpl service) {
        return Tasks.recurring(
                        "approval.delegation-expire", Schedules.fixedDelay(Duration.ofHours(1)))
                .execute((instance, context) -> service.expireDelegations());
    }
}

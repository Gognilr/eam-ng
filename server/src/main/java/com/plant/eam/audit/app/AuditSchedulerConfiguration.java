package com.plant.eam.audit.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class AuditSchedulerConfiguration {

    @Bean
    RecurringTask<Void> auditHashSealTask(AuditHashService auditHashService) {
        return Tasks.recurring("audit.hash-seal", Schedules.fixedDelay(Duration.ofSeconds(5)))
                .execute((instance, context) -> auditHashService.sealPending());
    }
}

package com.plant.eam.ops.app;

import com.github.kagkarlsson.scheduler.task.helper.*;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;

@Configuration
class OpsSchedulerConfiguration {
    @Bean
    RecurringTask<Void> backupStatusScan(ObjectProvider<BackupStatusService> service) {
        return Tasks.recurring(
                        "ops.backup-status-scan", Schedules.fixedDelay(Duration.ofMinutes(10)))
                .execute((instance, context) -> service.getObject().scan());
    }
}

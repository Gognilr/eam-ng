package com.plant.eam.sync.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.LocalTime;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class SyncSchedulerConfiguration {

    @Bean
    RecurringTask<Void> syncTombstoneCleanupTask(SyncService service) {
        return Tasks.recurring(
                        "sync.tombstone-cleanup",
                        Schedules.daily(ZoneId.of("Asia/Shanghai"), LocalTime.of(4, 30)))
                .execute((instance, context) -> service.cleanupTombstones());
    }
}

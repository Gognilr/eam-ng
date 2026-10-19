package com.plant.eam.schedule.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.LocalTime;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class ScheduleSchedulerConfiguration {

    @Bean
    RecurringTask<Void> scheduleDueScanTask(ScheduleService service) {
        return Tasks.recurring(
                        "schedule.due-scan",
                        Schedules.daily(ZoneId.of("Asia/Shanghai"), LocalTime.of(2, 0)))
                .execute((instance, context) -> service.scanDue());
    }
}

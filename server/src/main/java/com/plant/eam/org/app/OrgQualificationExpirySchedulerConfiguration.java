package com.plant.eam.org.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.LocalTime;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class OrgQualificationExpirySchedulerConfiguration {

    @Bean
    RecurringTask<Void> orgQualificationExpiryTask(OrgQualificationExpiryService service) {
        return Tasks.recurring(
                        "org.qualification-expiry",
                        Schedules.daily(ZoneId.of("Asia/Shanghai"), LocalTime.of(1, 0)))
                .execute((instance, context) -> service.runDailyCheck());
    }
}

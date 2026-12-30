package com.plant.eam.hazard.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.ZoneId;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class HazardJobs {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Bean
    RecurringTask<Void> hazardActRanking(ObjectProvider<PreventionLedger> service) {
        return Tasks.recurring("hazard.act-ranking", Schedules.cron("0 0 2 1 * *", ZONE))
                .execute((instance, context) -> service.getObject().archive());
    }

    @Bean
    RecurringTask<Void> hazardDeadlineCheck(ObjectProvider<PreventionLedger> service) {
        return Tasks.recurring("hazard.deadline-check", Schedules.cron("0 0 * * * *", ZONE))
                .execute((instance, context) -> service.getObject().deadlines());
    }
}

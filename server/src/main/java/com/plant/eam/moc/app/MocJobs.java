package com.plant.eam.moc.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.ZoneId;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class MocJobs {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Bean
    RecurringTask<Void> mocTemporaryExpiry(ObjectProvider<ChangeManagement> service) {
        return Tasks.recurring("moc.temporary-expiry", Schedules.cron("0 0 7 * * *", ZONE))
                .execute((instance, context) -> service.getObject().deadlines());
    }

    @Bean
    RecurringTask<Void> mocEmergencyOverdue(ObjectProvider<ChangeManagement> service) {
        return Tasks.recurring("moc.emergency-overdue", Schedules.cron("0 0 8 * * *", ZONE))
                .execute((instance, context) -> service.getObject().overdue());
    }
}

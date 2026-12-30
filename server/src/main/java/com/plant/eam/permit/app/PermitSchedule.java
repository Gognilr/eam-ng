package com.plant.eam.permit.app;

import com.github.kagkarlsson.scheduler.task.helper.*;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods = false)
class PermitSchedule {
    @Bean
    RecurringTask<Void> permitExpiry(ObjectProvider<PermitDesk> permits) {
        return Tasks.recurring("permit.expire", Schedules.fixedDelay(Duration.ofMinutes(1)))
                .execute((i, c) -> permits.getObject().scan());
    }
}

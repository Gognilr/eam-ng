package com.plant.eam.submission.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.ZoneId;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class SubmissionJobs {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Bean
    RecurringTask<Void> submissionDue(ObjectProvider<LocalSubmission> service) {
        return Tasks.recurring("submission.due", Schedules.cron("0 * * * * *", ZONE))
                .execute((instance, context) -> service.getObject().due());
    }
}

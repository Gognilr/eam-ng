package com.plant.eam.report.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.ZoneId;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ReportJobs {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Bean
    RecurringTask<Void> reportMonthlyDraft(ObjectProvider<MonthlyReports> service) {
        return Tasks.recurring("report.monthly-draft", Schedules.cron("0 0 6 1 * *", ZONE))
                .execute((instance, context) -> service.getObject().monthly());
    }

    @Bean
    RecurringTask<Void> reportManualReminder(ObjectProvider<MonthlyReports> service) {
        return Tasks.recurring("report.manual-reminder", Schedules.cron("0 0 8 * * *", ZONE))
                .execute((instance, context) -> service.getObject().notifyMissing());
    }

    @Bean
    RecurringTask<Void> reportNightly(ObjectProvider<MonthlyReports> service) {
        return Tasks.recurring("report.nightly", Schedules.cron("0 20 0 * * *", ZONE))
                .execute((instance, context) -> service.getObject().nightly());
    }
}

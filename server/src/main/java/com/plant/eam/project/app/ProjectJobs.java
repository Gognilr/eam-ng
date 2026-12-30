package com.plant.eam.project.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.ZoneId;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ProjectJobs {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Bean
    RecurringTask<Void> projectMilestoneCheck(
            ObjectProvider<Engineering> service, ObjectProvider<TurnaroundDesk> turnaround) {
        return Tasks.recurring("project.milestone-check", Schedules.cron("0 0 8 * * *", ZONE))
                .execute(
                        (instance, context) -> {
                            RuntimeException failure = null;
                            try {
                                service.getObject().remind();
                            } catch (RuntimeException ex) {
                                failure = ex;
                            }
                            try {
                                turnaround.getObject().remind();
                            } catch (RuntimeException ex) {
                                if (failure == null) throw ex;
                                failure.addSuppressed(ex);
                            }
                            if (failure != null) throw failure;
                        });
    }
}

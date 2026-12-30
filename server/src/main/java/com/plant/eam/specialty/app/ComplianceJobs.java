package com.plant.eam.specialty.app;

import com.github.kagkarlsson.scheduler.task.helper.*;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.LocalTime;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods = false)
class ComplianceJobs {
    @Bean
    RecurringTask<Void> complianceReminders(ObjectProvider<CompliancePlans> plans) {
        return Tasks.recurring(
                        "specialty.compliance-remind",
                        Schedules.daily(ComplianceStore.ZONE, LocalTime.of(7, 0)))
                .execute(
                        (i, c) -> {
                            RuntimeException failure = null;
                            for (var task : plans.getObject().pending())
                                try {
                                    plans.getObject().scan(task);
                                } catch (RuntimeException e) {
                                    failure = e;
                                }
                            if (failure != null) throw failure;
                        });
    }

    @Bean
    RecurringTask<Void> professionalDue(ObjectProvider<ProfessionalReminders> jobs) {
        return Tasks.recurring(
                        "specialty.professional-due",
                        Schedules.daily(ComplianceStore.ZONE, LocalTime.of(8, 0)))
                .execute((i, c) -> jobs.getObject().scan());
    }

    @Bean
    RecurringTask<Void> energyDue(ObjectProvider<EnergyDesk> jobs) {
        return Tasks.recurring(
                        "specialty.energy-due",
                        Schedules.fixedDelay(java.time.Duration.ofMinutes(1)))
                .execute((i, c) -> jobs.getObject().remind());
    }
}

package com.plant.eam.rule.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class RuleSimulationSchedulerConfiguration {

    @Bean
    RecurringTask<Void> ruleSimulationProcessTask(RuleSimulationService service) {
        return Tasks.recurring(
                        "rule.simulation-process", Schedules.fixedDelay(Duration.ofSeconds(5)))
                .execute((instance, context) -> service.processPending());
    }
}

package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.domain.InspectionWindows.*;

import com.github.kagkarlsson.scheduler.task.helper.*;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;

import java.time.*;

@Configuration(proxyBeanMethods = false)
class InspectionJob {
    @Bean
    RecurringTask<Void> inspectionTaskGenerate(
            PlanStore plans, ObjectProvider<InspectionGeneration> generation, Clock clock) {
        // hardcode-ok: B03 §11 每小时执行，使用平台 db-scheduler 和运行日志。
        return Tasks.recurring(
                        "inspection.task-generate", Schedules.fixedDelay(Duration.ofHours(1)))
                .execute(
                        (instance, context) -> {
                            var at = clock.instant();
                            RuntimeException failure = null;
                            for (var id :
                                    plans.enabled(
                                            at.atZone(ZONE).toLocalDate(),
                                            at.plus(HORIZON).atZone(ZONE).toLocalDate())) {
                                try {
                                    generation.getObject().fill(id);
                                } catch (RuntimeException ex) {
                                    if (failure == null) failure = ex;
                                }
                            }
                            if (failure != null) throw failure;
                        });
    }
}

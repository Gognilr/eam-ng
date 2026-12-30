package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.domain.InspectionWindows.*;

import com.github.kagkarlsson.scheduler.task.helper.*;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods = false)
class InspectionJob {
    @Bean
    RecurringTask<Void> specialOverdue(ObjectProvider<SpecialReminders> reminders) {
        // hardcode-ok: B03 §11 每天工厂时间 08:00 复核专项子任务。
        return Tasks.recurring(
                        "inspection.special-overdue", Schedules.daily(ZONE, LocalTime.of(8, 0)))
                .execute(
                        (instance, context) -> {
                            var jobs = reminders.getObject();
                            RuntimeException failure = null;
                            for (var id : jobs.due()) {
                                try {
                                    jobs.overdue(id);
                                } catch (RuntimeException ex) {
                                    if (failure == null) failure = ex;
                                }
                            }
                            if (failure != null) throw failure;
                        });
    }

    @Bean
    RecurringTask<Void> inspectionAnomalyDeadline(ObjectProvider<AnomalyReminders> reminders) {
        // hardcode-ok: B03 §11 异常超时任务每五分钟检查，时限取规则。
        return Tasks.recurring(
                        "inspection.anomaly-deadline", Schedules.fixedDelay(Duration.ofMinutes(5)))
                .execute((instance, context) -> remind(reminders.getObject(), false));
    }

    @Bean
    RecurringTask<Void> inspectionObserveDue(ObjectProvider<AnomalyReminders> reminders) {
        // hardcode-ok: B03 §11 每小时核对观察到期。
        return Tasks.recurring("inspection.observe-due", Schedules.fixedDelay(Duration.ofHours(1)))
                .execute((instance, context) -> remind(reminders.getObject(), true));
    }

    private void remind(AnomalyReminders service, boolean observation) {
        RuntimeException failure = null;
        for (var id : service.due(observation)) {
            try {
                service.remind(id, observation);
            } catch (RuntimeException ex) {
                if (failure == null) failure = ex;
            }
        }
        if (failure != null) throw failure;
    }

    @Bean
    RecurringTask<Void> inspectionTaskMissCheck(
            ObjectProvider<InspectionAssessmentService> assessments) {
        // hardcode-ok: B03 §11 每五分钟判定，逐任务事务，单项故障不能阻断其他任务。
        return Tasks.recurring(
                        "inspection.task-miss-check", Schedules.fixedDelay(Duration.ofMinutes(5)))
                .execute(
                        (instance, context) -> {
                            var service = assessments.getObject();
                            RuntimeException failure = null;
                            for (var id : service.due()) {
                                try {
                                    service.expire(id);
                                } catch (RuntimeException ex) {
                                    if (failure == null) failure = ex;
                                }
                            }
                            service.partitions();
                            if (failure != null) throw failure;
                        });
    }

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

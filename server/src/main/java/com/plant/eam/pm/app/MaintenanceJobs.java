package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;

import com.github.kagkarlsson.scheduler.task.helper.*;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods = false)
class MaintenanceJobs {
    // B05 §11 各对象独立事务，失败保留原实例并由调度记录。
    private void run(List<Row> rows, java.util.function.Consumer<Row> action) {
        RuntimeException failed = null;
        for (var row : rows)
            try {
                action.accept(row);
            } catch (RuntimeException ex) {
                if (failed == null) failed = ex;
            }
        if (failed != null) throw failed;
    }

    @Bean
    RecurringTask<Void> pmActivation(
            ObjectProvider<PmStore> store, ObjectProvider<Procedures> proc) {
        return Tasks.recurring("pm.proc-activate", Schedules.daily(ZONE, LocalTime.MIDNIGHT))
                .execute(
                        (i, c) ->
                                run(
                                        store.getObject().rows("PROC", null),
                                        proc.getObject()::activate));
    }

    @Bean
    RecurringTask<Void> pmPlanGeneration(
            ObjectProvider<PmStore> store,
            ObjectProvider<Plans> plans,
            ObjectProvider<DueDesk> due,
            ObjectProvider<OrderGeneration> orders) {
        return Tasks.recurring("pm.plan-wo-generate", Schedules.daily(ZONE, LocalTime.of(2, 30)))
                .execute(
                        (i, c) -> {
                            var s = store.getObject();
                            var all = new ArrayList<>(s.rows("DUE", null));
                            all.addAll(s.rows("ITEM", null));
                            var machines = new HashSet<UUID>();
                            RuntimeException failure = null;
                            try {
                                run(
                                        all,
                                        v -> {
                                            if ("DUE".equals(v.kind()) && v.is("DEFERRED"))
                                                due.getObject().resume(v.id());
                                        });
                            } catch (RuntimeException ex) {
                                failure = ex;
                            }
                            run(
                                    all,
                                    v -> {
                                        if ("ITEM".equals(v.kind())) {
                                            if (v.is("PENDING")) plans.getObject().auto(v.id());
                                            return;
                                        }
                                        if ((v.is("READY") || v.is("DEFERRED"))
                                                && machines.add(v.equipment()))
                                            orders.getObject().generate(v.equipment());
                                    });
                            if (failure != null) throw failure;
                        });
    }

    @Bean
    RecurringTask<Void> pmOverdue(ObjectProvider<PmStore> store, ObjectProvider<DueDesk> due) {
        return Tasks.recurring("pm.lube-overdue", Schedules.daily(ZONE, LocalTime.of(8, 0)))
                .execute(
                        (i, c) -> {
                            var s = store.getObject();
                            run(
                                    s.rows("DUE", null),
                                    v -> {
                                        if (!v.is("DONE")
                                                && !v.is("SKIPPED")
                                                && v.start() != null
                                                && v.start().isBefore(s.today()))
                                            due.getObject().alert(v, true);
                                    });
                        });
    }

    @Bean
    RecurringTask<Void> pmConditionForecast(ObjectProvider<ForecastJob> job) {
        return Tasks.recurring("pm.condition-forecast", Schedules.daily(ZONE, LocalTime.of(3, 30)))
                .execute((instance, context) -> job.getObject().run());
    }
}

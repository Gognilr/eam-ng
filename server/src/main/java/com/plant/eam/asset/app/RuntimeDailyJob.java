package com.plant.eam.asset.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import com.plant.eam.asset.domain.RuntimeTimeline;
import com.plant.eam.common.security.NoDataScope;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
@NoDataScope(reason = "B01 §11：固定后台任务按需结算上一自然日，每件单独锁定，与登记和作废共用派生算法")
class RuntimeDailyJob {
    @Bean
    RecurringTask<Void> assetQualitySnapshotTask(AssetQuality quality, Clock clock) {
        // hardcode-ok: B01 §11 上海时间每日 05:00。
        return Tasks.recurring(
                        "asset.quality-snapshot",
                        Schedules.daily(RuntimeTimeline.ZONE, LocalTime.of(5, 0)))
                .execute((instance, context) -> quality.snapshot(OffsetDateTime.now(clock)));
    }

    @Bean
    RecurringTask<Void> assetRuntimeDailyTask(
            JdbcTemplate db,
            PlatformTransactionManager manager,
            RunEventStore events,
            RuntimeDailyStore daily,
            Clock clock) {
        var tx = new TransactionTemplate(manager);
        // hardcode-ok: B01 §11 登记的每日任务时刻。
        return Tasks.recurring(
                        "asset.runtime-daily",
                        Schedules.daily(RuntimeTimeline.ZONE, LocalTime.of(0, 30)))
                .execute(
                        (instance, context) -> {
                            var now = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
                            var yesterday =
                                    now.atZoneSameInstant(RuntimeTimeline.ZONE)
                                            .toLocalDate()
                                            .minusDays(1);
                            var since =
                                    yesterday.atStartOfDay(RuntimeTimeline.ZONE).toOffsetDateTime();
                            var ids =
                                    db.queryForList(
                                            """
                            select id from asset.equipment
                            where running or last_run_event_at>=?
                            order by id
                            """,
                                            UUID.class,
                                            since);
                            for (var id : ids) {
                                tx.executeWithoutResult(
                                        status -> {
                                            db.queryForObject(
                                                    "select id from asset.equipment where id=? for update",
                                                    UUID.class,
                                                    id);
                                            daily.settle(id, events.timeline(id), yesterday, now);
                                        });
                            }
                        });
    }
}

package com.plant.eam.asset.app;

import com.plant.eam.asset.domain.RuntimeTimeline;
import com.plant.eam.asset.domain.RuntimeTimeline.Total;
import com.plant.eam.common.security.NoDataScope;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 已关闭的区间按原事件精度重建，开区间只汇总到给定截止时刻。 */
@Component
@NoDataScope(reason = "B01 §9/11：在已授权实物写锁内或每日内部结算按实物更新派生值，无对外通查入口")
class RuntimeDailyStore {
    private final JdbcTemplate db;

    RuntimeDailyStore(JdbcTemplate db) {
        this.db = db;
    }

    void rebuild(UUID equipment, RuntimeTimeline line, OffsetDateTime now, LocalDate from) {
        var zone = RuntimeTimeline.ZONE;
        var begin = from.atStartOfDay(zone).toInstant();
        var end = now.toInstant();
        var values = new TreeMap<LocalDate, Total>();
        if (begin.isBefore(end)) values.putAll(line.range(begin, end).days());
        // 作废可能令整日无运行区间；保留该行并清零。只计到当次受理时刻。
        var today = end.atZone(zone).toLocalDate();
        db.queryForList(
                        """
                select day from asset.runtime_daily where equipment_id=? and day between ? and ?
                """,
                        LocalDate.class,
                        equipment,
                        from,
                        today)
                .forEach(d -> values.putIfAbsent(d, Total.ZERO));
        if (line.last() != null) {
            var last = line.last().at().atZone(zone).toLocalDate();
            if (!last.isBefore(from) && !last.isAfter(today)) values.putIfAbsent(last, Total.ZERO);
        }
        var review = line.reviewDays();
        review.stream()
                .filter(day -> !day.isBefore(from) && !day.isAfter(today))
                .forEach(day -> values.putIfAbsent(day, Total.ZERO));
        save(equipment, values, review, now);
    }

    /** 夜间任务仅补齐已结束的自然日，重复执行不覆盖当天已登记的汇总。 */
    void settle(UUID equipment, RuntimeTimeline line, LocalDate yesterday, OffsetDateTime now) {
        if (line.firstAt() == null) return;
        var zone = RuntimeTimeline.ZONE;
        var latest =
                db.queryForObject(
                        """
                select max(day) from asset.runtime_daily where equipment_id=? and day<=?
                """,
                        LocalDate.class,
                        equipment,
                        yesterday);
        var first = latest == null ? line.firstAt().atZone(zone).toLocalDate() : latest;
        if (first.isAfter(yesterday)) return;
        var range =
                line.range(
                        first.atStartOfDay(zone).toInstant(),
                        yesterday.plusDays(1).atStartOfDay(zone).toInstant());
        var values = new TreeMap<>(range.days());
        values.putIfAbsent(yesterday, Total.ZERO);
        save(equipment, values, line.reviewDays(), now);
    }

    private void save(
            UUID equipment,
            Map<LocalDate, Total> values,
            Set<LocalDate> review,
            OffsetDateTime now) {
        if (values.isEmpty()) return;
        db.batchUpdate(
                """
                insert into asset.runtime_daily as d
                    (equipment_id,day,run_micros,run_hours,start_count,needs_review,computed_at)
                values(?,?,?,?,?,?,?)
                on conflict(equipment_id,day) do update set run_micros=excluded.run_micros,
                    run_hours=excluded.run_hours, start_count=excluded.start_count,
                    needs_review=excluded.needs_review, computed_at=excluded.computed_at
                where (d.run_micros,d.run_hours,d.start_count,d.needs_review) is distinct from
                    (excluded.run_micros,excluded.run_hours,excluded.start_count,excluded.needs_review)
                """,
                values.entrySet(),
                500,
                (ps, entry) -> {
                    var total = entry.getValue();
                    ps.setObject(1, equipment);
                    ps.setObject(2, entry.getKey());
                    ps.setLong(3, total.micros());
                    ps.setBigDecimal(4, total.hours());
                    ps.setInt(5, total.starts());
                    ps.setBoolean(6, review.contains(entry.getKey()));
                    ps.setObject(7, now);
                });
    }
}

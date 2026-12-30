package com.plant.eam.inspection.domain;

import static com.plant.eam.inspection.api.PlanModel.*;
import static com.plant.eam.inspection.domain.InspectionErrors.*;

import com.plant.eam.common.api.BizException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** B03 §3.3，起点含、终点不含；业务日期按 02 §3 的工厂时区。 */
public final class InspectionWindows {
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    // hardcode-ok: B03 §3.3 和 §11 明确的技术调度跨度。
    public static final Duration HORIZON = Duration.ofHours(24);

    @FunctionalInterface
    public interface MonthAnchor {
        LocalDate date(YearMonth month, int day);
    }

    private final MonthAnchor monthly;

    public InspectionWindows(MonthAnchor monthly) {
        this.monthly = monthly;
    }

    private static LocalTime time(String text, InspectionErrors error) {
        if (text == null || !text.matches("[0-2][0-9]:[0-5][0-9]")) throw new BizException(error);
        try {
            return LocalTime.parse(text);
        } catch (DateTimeException e) {
            throw new BizException(error);
        }
    }

    public static List<LocalTime> times(List<String> values, InspectionErrors error) {
        if (values == null || values.isEmpty()) throw new BizException(error);
        var result = values.stream().map(t -> time(t, error)).distinct().sorted().toList();
        if (result.size() != values.size()) throw new BizException(error);
        return result;
    }

    private static void require(boolean condition) {
        if (!condition) throw new BizException(FREQUENCY);
    }

    private static List<LocalTime> validate(Frequency f, List<String> shifts) {
        var kind = f.kind();
        boolean hourly = kind == FrequencyKind.EVERY_N_HOURS;
        boolean weekly = kind == FrequencyKind.WEEKLY;
        boolean monthly = kind == FrequencyKind.MONTHLY;
        boolean shift = kind == FrequencyKind.PER_SHIFT;
        require(
                (hourly || weekly || monthly || kind == FrequencyKind.DAILY)
                        == (f.anchor() != null));
        require(hourly == (f.hours() != null) && (!hourly || f.hours() > 0));
        require(
                weekly == (f.dayOfWeek() != null)
                        && (!weekly
                                || f.dayOfWeek() >= 1
                                        && f.dayOfWeek() <= java.time.DayOfWeek.SUNDAY.getValue()));
        require(
                monthly == (f.dayOfMonth() != null)
                        && (!monthly
                                || f.dayOfMonth() >= 1
                                        && f.dayOfMonth()
                                                <= java.time.temporal.ChronoField.DAY_OF_MONTH
                                                        .range()
                                                        .getMaximum()));
        require(shift == (f.shiftOffsetsMinutes() != null));
        require((kind == FrequencyKind.EVENT) == (f.event() != null));
        require((kind == FrequencyKind.TIMES_OF_DAY) == (f.times() != null));
        if (f.anchor() != null) return List.of(time(f.anchor(), FREQUENCY));
        if (f.times() != null) return times(f.times(), FREQUENCY);
        if (!shift) return List.of();

        var clocks = times(shifts, SHIFTS);
        var offsets = f.shiftOffsetsMinutes();
        require(!offsets.isEmpty() && new HashSet<>(offsets).size() == offsets.size());
        for (int i = 0; i < clocks.size(); i++) {
            long minutes =
                    ChronoUnit.MINUTES.between(clocks.get(i), clocks.get((i + 1) % clocks.size()));
            if (minutes <= 0) minutes += Duration.ofDays(1).toMinutes();
            for (var offset : offsets) {
                if (offset == null || offset < 0 || offset >= minutes)
                    throw new BizException(SHIFTS);
            }
        }
        return clocks;
    }

    public static boolean valid(LocalDate from, LocalDate to, OffsetDateTime start) {
        var date = start.atZoneSameInstant(ZONE).toLocalDate();
        return !date.isBefore(from) && (to == null || !date.isAfter(to));
    }

    public List<OffsetDateTime> starts(
            LocalDate from,
            LocalDate to,
            Frequency f,
            List<String> shifts,
            OffsetDateTime since,
            OffsetDateTime until) {
        require(to == null || !to.isBefore(from));
        var times = validate(f, shifts);
        var result = new TreeSet<OffsetDateTime>(OffsetDateTime.timeLineOrder());
        var first = since.atZoneSameInstant(ZONE).toLocalDate();
        var last = until.atZoneSameInstant(ZONE).toLocalDate();
        if (f.kind() == FrequencyKind.EVERY_N_HOURS) {
            var anchor = from.atTime(times.getFirst()).atZone(ZONE);
            long elapsed =
                    Math.max(0, ChronoUnit.HOURS.between(anchor.toInstant(), since.toInstant()));
            long step = f.hours();
            for (var t = anchor.plusHours(elapsed / step * step);
                    t.toInstant().isBefore(until.toInstant());
                    t = t.plusHours(step)) {
                result.add(t.toOffsetDateTime());
            }
        } else {
            // 前一日的末班可以在本日零点以后产生任务。
            for (var date = first.minusDays(1); !date.isAfter(last); date = date.plusDays(1)) {
                if (f.dayOfWeek() != null && date.getDayOfWeek().getValue() != f.dayOfWeek())
                    continue;
                if (f.dayOfMonth() != null
                        && !monthly.date(YearMonth.from(date), f.dayOfMonth()).equals(date))
                    continue;
                for (var time : times) {
                    var local = date.atTime(time).atZone(ZONE);
                    if (f.kind() == FrequencyKind.PER_SHIFT) {
                        for (int offset : f.shiftOffsetsMinutes())
                            result.add(local.plusMinutes(offset).toOffsetDateTime());
                    } else result.add(local.toOffsetDateTime());
                }
            }
        }
        return result.stream()
                .filter(t -> !t.isBefore(since) && t.isBefore(until) && valid(from, to, t))
                .toList();
    }
}

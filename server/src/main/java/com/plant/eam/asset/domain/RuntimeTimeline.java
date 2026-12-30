package com.plant.eam.asset.domain;

import static com.plant.eam.asset.api.RunEventType.*;
import static com.plant.eam.asset.domain.AssetErrors.*;

import com.plant.eam.asset.api.RunEventType;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** B01 §3.5：一个实物的有效事实。只认相邻 START—STOP，最后一次 START 才可计到截止时刻。 */
public final class RuntimeTimeline {
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal MICROS_PER_HOUR = BigDecimal.valueOf(3_600_000_000L);

    public record Point(RunEventType type, Instant at) {}

    public record Total(long micros, int starts) {
        public static final Total ZERO = new Total(0, 0);

        public Total plus(Total other) {
            return new Total(
                    Math.addExact(micros, other.micros), Math.addExact(starts, other.starts));
        }

        public BigDecimal hours() {
            // 小时可能是无限循环小数。微秒为原值，换算精度足以分辨周期阈值前一微秒。
            return BigDecimal.valueOf(micros).divide(MICROS_PER_HOUR, 15, RoundingMode.HALF_UP);
        }
    }

    public record Range(Total total, NavigableMap<LocalDate, Total> days) {}

    private final List<Point> points;
    private final int gaps;

    private RuntimeTimeline(List<Point> points) {
        this.points = List.copyOf(points);
        Point prior = null;
        int missing = 0;
        for (var p : points) {
            if (prior != null && !p.at().isAfter(prior.at())) throw sequence();
            if (prior == null ? p.type() == STOP : p.type() == prior.type()) missing++;
            prior = p;
        }
        this.gaps = missing;
    }

    public static RuntimeTimeline of(List<Point> points) {
        return new RuntimeTimeline(points);
    }

    public boolean needsReview() {
        return gaps != 0;
    }

    /** 更正只可能改变该时刻前一个未闭合启动及后续配对。 */
    public Instant affectedSince(Instant change) {
        for (int i = points.size() - 1; i >= 0; i--) {
            var p = points.get(i);
            if (p.at().isBefore(change)) return p.type() == START ? p.at() : change;
        }
        return change;
    }

    public Set<LocalDate> reviewDays() {
        if (!needsReview()) return Set.of();
        var result = new TreeSet<LocalDate>();
        Point previous = null;
        for (var p : points) {
            if (previous == null ? p.type() == STOP : previous.type() == p.type()) {
                var day = p.at().atZone(ZONE).toLocalDate();
                if (p.type() == START) {
                    var start = previous.at().atZone(ZONE).toLocalDate();
                    start.datesUntil(day).forEach(result::add);
                }
                result.add(day);
            }
            previous = p;
        }
        return Set.copyOf(result);
    }

    public Instant firstAt() {
        return points.isEmpty() ? null : points.getFirst().at();
    }

    public Point last() {
        return points.isEmpty() ? null : points.getLast();
    }

    public boolean runningAt(Instant at) {
        for (int i = points.size() - 1; i >= 0; i--) {
            var p = points.get(i);
            if (!p.at().isAfter(at)) return p.type() == START;
        }
        return false;
    }

    public void requireRecordable(
            Point event, Instant cutoff, boolean confirmed, Instant inferred) {
        if (event.at().isAfter(cutoff)) throw sequence();
        if (needsReview()) {
            // 作废可能留下断点。只接受能减少断点的补录，不以补录为由放过乱序。
            if (confirmed || inferred != null) throw sequence();
            var next = new ArrayList<>(points);
            int pos = Collections.binarySearch(points, event, Comparator.comparing(Point::at));
            if (pos >= 0) throw sequence();
            next.add(-pos - 1, event);
            if (of(next).gaps >= gaps) throw sequence();
            return;
        }
        var previous = last();
        if (previous != null && !event.at().isAfter(previous.at())) throw sequence();
        boolean open = previous != null && previous.type() == START;
        if (open && event.type() == START) {
            if (!confirmed || inferred == null)
                throw new BizException(RUN_STOP_CONFIRMATION_REQUIRED);
            if (!inferred.isAfter(previous.at()) || !inferred.isBefore(event.at()))
                throw sequence();
        } else if (confirmed || inferred != null || (!open && event.type() == STOP)) {
            throw sequence();
        }
    }

    public record Segment(
            Instant start, Instant stop, Instant conflict, Instant from, Instant to) {}

    public List<Segment> segments(Instant from, Instant to) {
        var result = new ArrayList<Segment>();
        for (int i = 0; i < points.size(); i++) {
            var p = points.get(i);
            if (!p.at().isBefore(to)) break;
            if (p.type() != START) continue;
            var next = i + 1 < points.size() ? points.get(i + 1) : null;
            var end = next == null || next.at().isAfter(to) ? to : next.at();
            var begin = p.at().isBefore(from) ? from : p.at();
            if (begin.isBefore(end))
                result.add(
                        new Segment(
                                p.at(),
                                next != null && next.type() == STOP ? next.at() : null,
                                next != null && next.type() == START ? next.at() : null,
                                begin,
                                end));
        }
        return List.copyOf(result);
    }

    public Total cumulative(Instant to) {
        return measure(null, to, null);
    }

    public Range range(Instant from, Instant to) {
        if (from == null || to == null || !from.isBefore(to))
            throw new BizException(CommonErrors.BAD_REQUEST);
        var days = new TreeMap<LocalDate, Total>();
        return new Range(measure(from, to, days), Collections.unmodifiableNavigableMap(days));
    }

    private Total measure(Instant from, Instant to, Map<LocalDate, Total> days) {
        Total result = Total.ZERO;
        for (int i = 0; i < points.size(); i++) {
            var p = points.get(i);
            if (!p.at().isBefore(to)) break;
            if (p.type() != START) continue;
            var next = i + 1 < points.size() ? points.get(i + 1) : null;
            if (next != null && next.type() != STOP) continue;
            var end = next == null || next.at().isAfter(to) ? to : next.at();
            var begin = from != null && p.at().isBefore(from) ? from : p.at();
            if (!begin.isBefore(end)) continue;
            int starts = begin.equals(p.at()) ? 1 : 0;
            result = result.plus(new Total(ChronoUnit.MICROS.between(begin, end), starts));
            if (days != null) split(days, begin, end, starts);
        }
        return result;
    }

    private static void split(Map<LocalDate, Total> days, Instant begin, Instant end, int starts) {
        while (begin.isBefore(end)) {
            var day = begin.atZone(ZONE).toLocalDate();
            var midnight = day.plusDays(1).atStartOfDay(ZONE).toInstant();
            var until = end.isBefore(midnight) ? end : midnight;
            days.merge(
                    day, new Total(ChronoUnit.MICROS.between(begin, until), starts), Total::plus);
            begin = until;
            starts = 0;
        }
    }

    private static BizException sequence() {
        return new BizException(RUN_SEQUENCE_INVALID);
    }
}

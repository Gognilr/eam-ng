package com.plant.eam.pm.domain;

import com.plant.eam.inspection.api.ConditionSeries.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** B05 §3.9。以计算时刻为零点，保留亚日时间。拟合使用所有异时点对。 */
public final class ForecastMath {
    private static final int POINTS_FOR_SLOPE = 2;

    private ForecastMath() {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastSettings")
    public record Settings(int window, int minimum, int lead) {
        public Settings {
            if (window < 1 || minimum < POINTS_FOR_SLOPE || lead < 1)
                throw new IllegalArgumentException("预测参数不合法");
        }
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastEstimate")
    public record Estimate(
            String side,
            double slope,
            double consistency,
            double fitted,
            BigDecimal limit,
            double days,
            Instant crossing) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastScore")
    public record Score(int falseAlarms, int missed) {}

    public record Trial(Score robust, Score simple, int hits, Instant split, Instant end) {}

    // B05 §3.9 固定统计定义。所有异时点对都计入分母，包括水平斜率。
    private static boolean significant(long agreeingPairs, long totalPairs) {
        final long minimumPercent = 70;
        final long fullPercent = 100;
        return agreeingPairs * fullPercent >= totalPairs * minimumPercent;
    }

    private static double median(double[] values) {
        Arrays.sort(values);
        int n = values.length;
        return (values[(n - 1) / 2] + values[n / 2]) / 2;
    }

    private static double days(Instant start, Instant end) {
        var span = Duration.between(start, end);
        return (span.getSeconds() + span.getNano() / 1e9) / 86400;
    }

    public static Trace window(Trace trace, Settings config, Instant now) {
        var from = now.minus(Duration.ofDays(config.window()));
        return trace.with(
                trace.samples().stream()
                        .filter(
                                p ->
                                        !p.at().isBefore(from)
                                                && !p.at().isAfter(now)
                                                && !p.received().isAfter(now))
                        .toList());
    }

    public static Optional<Estimate> predict(Trace trace, Settings config, Instant now) {
        return fit(window(trace, config, now), config, now, false);
    }

    private static Optional<Estimate> fit(
            Trace trace, Settings config, Instant now, boolean simple) {
        var points = trace.samples();
        int n = points.size();
        if (n < config.minimum()) return Optional.empty();
        var last = points.getLast().value();
        if (trace.high() != null && last.compareTo(trace.high()) >= 0
                || trace.low() != null && last.compareTo(trace.low()) <= 0) return Optional.empty();
        double[] x = new double[n], y = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = days(now, points.get(i).at());
            y[i] = points.get(i).value().doubleValue();
            if (i > 0 && x[i] <= x[i - 1]) return Optional.empty();
        }
        double slope, fitted, consistency;
        if (simple) {
            slope = (y[n - 1] - y[0]) / (x[n - 1] - x[0]);
            fitted = y[n - 1] - slope * x[n - 1];
            consistency = 0;
        } else {
            var slopes = new double[Math.toIntExact((long) n * (n - 1) / 2)];
            int index = 0, positive = 0, negative = 0;
            for (int i = 0; i < n; i++)
                for (int k = i + 1; k < n; k++) {
                    double s = (y[k] - y[i]) / (x[k] - x[i]);
                    slopes[index++] = s;
                    if (s > 0) positive++;
                    if (s < 0) negative++;
                }
            slope = median(slopes);
            int agree = slope > 0 ? positive : negative;
            if (!significant(agree, index)) return Optional.empty();
            consistency = 100.0 * agree / index;
            double[] intercepts = new double[n];
            for (int i = 0; i < n; i++) intercepts[i] = y[i] - slope * x[i];
            fitted = median(intercepts);
        }
        BigDecimal limit = slope > 0 ? trace.high() : trace.low();
        if (limit == null || slope == 0) return Optional.empty();
        double lead = (limit.doubleValue() - fitted) / slope;
        if (!(lead > 0 && lead <= config.lead())) return Optional.empty();
        return Optional.of(
                new Estimate(
                        slope > 0 ? "HIGH" : "LOW",
                        slope,
                        consistency,
                        fitted,
                        limit,
                        lead,
                        now.plusMillis(Math.round(lead * 86400000))));
    }

    private static Score score(Optional<Estimate> estimate, Set<String> actual) {
        int matched = estimate.isPresent() && actual.contains(estimate.get().side()) ? 1 : 0;
        return new Score((estimate.isPresent() ? 1 : 0) - matched, actual.size() - matched);
    }

    public static Optional<Trial> trial(Trace trace, Settings config) {
        if (trace.samples().isEmpty()) return Optional.empty();
        Instant end = trace.samples().getLast().at();
        if (trace.samples()
                .getFirst()
                .at()
                .atZone(ZoneId.of("Asia/Shanghai"))
                .plusMonths(3)
                .toInstant()
                .isAfter(end)) return Optional.empty();
        Instant split = end.minus(Duration.ofDays(config.lead()));
        Trace training = window(trace, config, split);
        if (training.samples().size() < config.minimum()) return Optional.empty();
        var last = training.samples().getLast().value();
        if (trace.high() != null && last.compareTo(trace.high()) >= 0
                || trace.low() != null && last.compareTo(trace.low()) <= 0) return Optional.empty();
        Set<String> actual = new HashSet<>();
        for (var sample : trace.samples())
            if (sample.at().isAfter(split)) {
                if (trace.high() != null && sample.value().compareTo(trace.high()) >= 0)
                    actual.add("HIGH");
                if (trace.low() != null && sample.value().compareTo(trace.low()) <= 0)
                    actual.add("LOW");
            }
        return Optional.of(
                new Trial(
                        score(fit(training, config, split, false), actual),
                        score(fit(training, config, split, true), actual),
                        actual.size(),
                        split,
                        end));
    }
}

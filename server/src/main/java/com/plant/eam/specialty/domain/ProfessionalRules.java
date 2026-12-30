package com.plant.eam.specialty.domain;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.moc.api.MocApi.MocStatus;
import com.plant.eam.specialty.api.MeterValidityApi.MeterValidity;
import com.plant.eam.specialty.api.ProfessionalModel.*;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

public final class ProfessionalRules {
    private ProfessionalRules() {}

    private static final MathContext MC = MathContext.DECIMAL128;

    static void check(boolean ok) {
        if (!ok) throw new BizException(CommonErrors.BAD_REQUEST);
    }

    public static boolean passed(List<Standard> items, List<BigDecimal> values) {
        check(items != null && !items.isEmpty() && values != null && items.size() == values.size());
        boolean pass = true;
        var names = new HashSet<String>();
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            var value = values.get(i);
            check(
                    item != null
                            && value != null
                            && item.item() != null
                            && !item.item().isBlank()
                            && names.add(item.item())
                            && item.unit() != null
                            && !item.unit().isBlank()
                            && (item.low() != null || item.high() != null)
                            && (item.low() == null
                                    || item.high() == null
                                    || item.low().compareTo(item.high()) <= 0));
            if (item.low() != null && value.compareTo(item.low()) < 0
                    || item.high() != null && value.compareTo(item.high()) > 0) pass = false;
        }
        return pass;
    }

    public static String approved(UUID id, int version, MocStatus proof) {
        if (proof == null
                || !proof.permitted()
                || !proof.id().equals(id)
                || version != proof.version()
                || proof.number() == null
                || proof.number().isBlank()) throw new BizException(CommonErrors.VERSION_CONFLICT);
        return proof.number();
    }

    public record Outage(OffsetDateTime from, OffsetDateTime until) {}

    public static Boolean inService(OffsetDateTime at, Boolean commissioned, List<Outage> periods) {
        if (commissioned == null || periods == null) return null;
        boolean online = commissioned;
        for (var p : periods) {
            if (p.from() == null || p.until() != null && p.until().isBefore(p.from())) return null;
            if (!at.isBefore(p.from()) && (p.until() == null || at.isBefore(p.until())))
                online = false;
        }
        return online;
    }

    public record Sample(
            String segment, String unit, String method, LocalDate day, BigDecimal value) {}

    private static BigDecimal years(LocalDate from, LocalDate to) {
        long whole = ChronoUnit.YEARS.between(from, to);
        var anniversary = from.plusYears(whole);
        return BigDecimal.valueOf(whole)
                .add(
                        BigDecimal.valueOf(ChronoUnit.DAYS.between(anniversary, to))
                                .divide(
                                        BigDecimal.valueOf(
                                                ChronoUnit.DAYS.between(
                                                        anniversary, from.plusYears(whole + 1))),
                                        MC));
    }

    // B10 3.5 原始壁厚不代替上一次实测。缺基线、换段或改单位均不连线。
    public static SpecTrend trend(SpecPlan p, Sample prev, LocalDate day, BigDecimal value) {
        if (prev == null
                || prev.value() == null
                || prev.day() == null
                || value == null
                || p.original == null
                || p.minimum == null
                || p.baseline == null
                || !day.isAfter(prev.day())
                || prev.day().isBefore(p.baseline)
                || p.segment == null
                || !p.segment.equals(prev.segment())
                || p.unit == null
                || !p.unit.equals(prev.unit())
                || p.method == null
                || !p.method.equals(prev.method())) return null;
        var recent = prev.value().subtract(value).divide(years(prev.day(), day), MC);
        var total = p.original.subtract(value).divide(years(p.baseline, day), MC);
        var fastest = recent.max(total);
        return new SpecTrend(
                recent,
                total,
                fastest.signum() <= 0
                        ? null
                        : value.subtract(p.minimum).max(BigDecimal.ZERO).divide(fastest, MC));
    }

    public static boolean leaks(BigDecimal value, BigDecimal limit) {
        return value.compareTo(limit) > 0;
    }

    public static UUID certificate(UUID id, LocalDate day, MeterValidity v) {
        check(
                v != null
                        && v.valid()
                        && id.equals(v.meterId())
                        && v.certificateVersion() != null
                        && v.validFrom() != null
                        && v.validUntil() != null
                        && !day.isBefore(v.validFrom())
                        && !day.isAfter(v.validUntil()));
        return v.certificateVersion();
    }

    public static boolean qualified(boolean certificate, boolean project) {
        return certificate && project;
    }

    public static boolean firstPass(Boolean previous, boolean pass) {
        return previous == null ? pass : previous;
    }

    public static BigDecimal rate(int n, int d) {
        return d == 0
                ? null
                : BigDecimal.valueOf(n * 100L)
                        .divide(BigDecimal.valueOf(d), 4, java.math.RoundingMode.HALF_UP);
    }

    public static void samePlace(UUID location, UUID actual, UUID installation, UUID current) {
        if (location == null
                || !location.equals(actual)
                || installation == null
                || !installation.equals(current)) throw new BizException(CommonErrors.NOT_FOUND);
    }
}

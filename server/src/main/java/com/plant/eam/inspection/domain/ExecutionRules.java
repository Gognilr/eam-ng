package com.plant.eam.inspection.domain;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.domain.CheckRules.*;

import com.plant.eam.common.api.BizException;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public final class ExecutionRules {
    private static final int TEXT_LENGTH = 500;
    private static final int VALUE_SCALE = 6;
    private static final int VALUE_INTEGER_DIGITS = 12;

    private ExecutionRules() {}

    public enum Timing {
        ON_TIME,
        DELAYED_UPLOAD,
        LATE,
        SUSPECT
    }

    public record Photo(UUID fileId, String sha256) {}

    public record Reading(
            UUID id,
            UUID checkItemId,
            String pointCode,
            String observeResult,
            String phenomenonCode,
            BigDecimal valueNum,
            Integer valueInt,
            String valueText,
            List<Photo> photos) {}

    public static Timing timing(
            OffsetDateTime end,
            OffsetDateTime device,
            OffsetDateTime received,
            int hours,
            boolean suspect) {
        if (hours < 0
                || received.isAfter(end.plusHours(hours))
                || !suspect && device.isAfter(end.plusHours(hours)))
            throw new BizException(InspectionErrors.WINDOW);
        if (suspect) return Timing.SUSPECT;
        if (device.isAfter(end)) return Timing.LATE;
        return received.isAfter(end) ? Timing.DELAYED_UPLOAD : Timing.ON_TIME;
    }

    public static void requireTag(String expected, String uid, String reason, List<Photo> photos) {
        if (expected == null || expected.isBlank()) throw new BizException(InspectionErrors.TAG);
        if (uid == null) {
            if (reason == null
                    || reason.isBlank()
                    || reason.length() > TEXT_LENGTH
                    || photos.isEmpty()) throw new BizException(InspectionErrors.TAG);
        } else if (!uid.equals(expected) || reason != null || !photos.isEmpty())
            throw new BizException(InspectionErrors.TAG);
    }

    public static boolean tooFast(
            OffsetDateTime previous, OffsetDateTime current, Integer interval, Integer fallback) {
        Integer seconds = interval == null ? fallback : interval;
        return previous != null
                && seconds != null
                && current.isBefore(previous.plusSeconds(seconds));
    }

    public static boolean repeated(BigDecimal value, List<BigDecimal> prior, int threshold) {
        return value != null
                && threshold > 0
                && prior.size() >= threshold - 1
                && prior.stream()
                        .limit(threshold - 1L)
                        .allMatch(v -> v != null && value.compareTo(v) == 0);
    }

    public static Map<String, UUID> targets(
            boolean enabled, String policy, UUID team, UUID person) {
        Map<String, UUID> result = new LinkedHashMap<>();
        if (enabled) {
            if (team != null && ("TEAM".equals(policy) || "BOTH".equals(policy)))
                result.put("TEAM", team);
            if (person != null && ("PERSON".equals(policy) || "BOTH".equals(policy)))
                result.put("PERSON", person);
        }
        return Map.copyOf(result);
    }

    public static ResultLevel level(
            CheckDefinition item, Reading row, CheckOptions options, boolean batch) {
        var type = item.itemType();
        if (batch && (type != CheckType.OBSERVE || !"NORMAL".equals(row.observeResult()))
                || (type == CheckType.MEASURE) != (row.valueNum() != null)
                || (type == CheckType.COUNT) != (row.valueInt() != null)
                || (type == CheckType.TEXT) != (row.valueText() != null)
                || type != CheckType.OBSERVE
                        && (row.observeResult() != null || row.phenomenonCode() != null))
            throw invalid();
        var result =
                switch (type) {
                    case MEASURE -> {
                        var v = row.valueNum();
                        if (v.scale() > VALUE_SCALE
                                || (long) v.precision() - v.scale() > VALUE_INTEGER_DIGITS)
                            throw invalid();
                        yield measure(
                                v,
                                item.warnLow(),
                                item.warnHigh(),
                                item.alarmLow(),
                                item.alarmHigh());
                    }
                    case COUNT -> {
                        if (row.valueInt() < 0) throw invalid();
                        yield row.valueInt() == 0
                                ? ResultLevel.NORMAL
                                : ResultLevel.valueOf(item.countLevel().name());
                    }
                    case OBSERVE -> observation(item, row, options);
                    case TEXT -> {
                        if (row.valueText().isBlank() || row.valueText().length() > TEXT_LENGTH)
                            throw invalid();
                        yield ResultLevel.NORMAL;
                    }
                    case PHOTO -> ResultLevel.NORMAL;
                };
        if (needsPhoto(item, result) && row.photos().isEmpty())
            throw new BizException(InspectionErrors.PHOTO);
        return result;
    }

    private static ResultLevel observation(
            CheckDefinition item, Reading row, CheckOptions options) {
        var code = row.phenomenonCode();
        if ("NORMAL".equals(row.observeResult()) && code == null) return ResultLevel.NORMAL;
        if (!"ABNORMAL".equals(row.observeResult()) || code == null) throw invalid();
        if (!item.phenomena().isEmpty()) {
            var p =
                    item.phenomena().stream()
                            .filter(v -> code.equals(v.code()))
                            .findFirst()
                            .orElseThrow(CheckRules::invalid);
            if (p.level() != null) return ResultLevel.valueOf(p.level().name());
        }
        return options.phenomena().stream()
                .filter(v -> code.equals(v.code()) && v.defaultLevel() != null)
                .map(v -> ResultLevel.valueOf(v.defaultLevel().name()))
                .findFirst()
                .orElseThrow(CheckRules::invalid);
    }
}

package com.plant.eam.inspection.domain;

import static com.plant.eam.inspection.api.InspectionModel.*;

import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;

import java.math.BigDecimal;
import java.util.*;

public final class CheckRules {
    private CheckRules() {}

    public static boolean controlled(String kind, String mode) {
        return ("EX_PAD".equals(kind) && "SHARED".equals(mode))
                || ("EX_PHONE".equals(kind) && ("SHARED".equals(mode) || "PERSONAL".equals(mode)));
    }

    public static boolean applies(boolean enabled, List<UseState> states, String current) {
        return enabled
                && !"UNDER_REPAIR".equals(current)
                && states.stream().anyMatch(s -> s.name().equals(current));
    }

    public static boolean needsPhoto(CheckDefinition item, ResultLevel level) {
        return item.itemType() == CheckType.PHOTO
                || item.photoRule() == PhotoRule.ALWAYS
                || item.photoRule() == PhotoRule.ON_ABNORMAL && level != ResultLevel.NORMAL;
    }

    private static boolean above(BigDecimal a, BigDecimal b) {
        return a != null && b != null && a.compareTo(b) > 0;
    }

    public static ResultLevel measure(
            BigDecimal value, BigDecimal wl, BigDecimal wh, BigDecimal al, BigDecimal ah) {
        Objects.requireNonNull(value);
        if (above(al, value) || above(value, ah)) return ResultLevel.ALARM;
        return above(wl, value) || above(value, wh) ? ResultLevel.WARN : ResultLevel.NORMAL;
    }

    public static void limits(BigDecimal wl, BigDecimal wh, BigDecimal al, BigDecimal ah) {
        if (above(al, wl)
                || above(al, wh)
                || above(al, ah)
                || above(wl, wh)
                || above(wl, ah)
                || above(wh, ah)) throw invalid();
    }

    public static void validate(CheckDefinition item) {
        if (!item.code().equals(item.code().strip())) throw invalid();
        unique(item.applicableStates());
        unique(item.points().stream().map(MeasuringPoint::code).toList());
        unique(item.phenomena().stream().map(Phenomenon::code).toList());
        limits(item.warnLow(), item.warnHigh(), item.alarmLow(), item.alarmHigh());
        if (item.itemType() == CheckType.MEASURE) {
            if (item.unitCode() == null || item.unitCode().isBlank()) throw invalid();
        } else if (item.warnLow() != null
                || item.warnHigh() != null
                || item.alarmLow() != null
                || item.alarmHigh() != null
                || item.trendRiseCount() != null
                || item.trendRatePct() != null
                || item.unitCode() != null) throw invalid();
        if (item.itemType() != CheckType.OBSERVE && !item.phenomena().isEmpty()) throw invalid();
        if ((item.itemType() == CheckType.COUNT) != (item.countLevel() != null)) throw invalid();
        if (item.itemType() != CheckType.COUNT && item.leakKind() != null) throw invalid();
    }

    public static void unique(List<?> values) {
        if (new HashSet<>(values).size() != values.size()) throw invalid();
    }

    public static Difference compare(CheckItem standard, CheckItem local) {
        if (local == null) return Difference.MISSING;
        if (local.sourceStdItemId() == null) return Difference.MANUAL;
        if (standard == null || !standard.id().equals(local.sourceStdItemId()))
            return Difference.OTHER_CLASS;
        if (local.customized()) return Difference.CUSTOMIZED;
        return Objects.equals(local.sourceVersion(), standard.version())
                ? Difference.SAME
                : Difference.CHANGED;
    }

    public static BizException invalid() {
        return new BizException(CommonErrors.VALIDATION_FAILED);
    }
}

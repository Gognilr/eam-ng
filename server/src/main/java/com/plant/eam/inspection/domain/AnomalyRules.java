package com.plant.eam.inspection.domain;

import com.plant.eam.common.api.BizException;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

/** B03 §3.6、§4.2。序列从当前读数开始向前排列。 */
public final class AnomalyRules {
    private static final int POINTS_FOR_SLOPE = 2;

    private AnomalyRules() {}

    public record Sample(OffsetDateTime time, BigDecimal value) {}

    public static String trend(List<Sample> samples, int rises, BigDecimal rate) {
        if (rises <= 0 || samples.size() < POINTS_FOR_SLOPE) return null;
        for (int i = 1; i < samples.size(); i++) {
            var next = samples.get(i - 1);
            var prior = samples.get(i);
            if (!prior.time().isBefore(next.time())) return null;
            var delta = next.value().subtract(prior.value());
            if (i == 1
                    && rate != null
                    && prior.value().signum() != 0
                    && delta.abs().movePointRight(2).compareTo(prior.value().abs().multiply(rate))
                            > 0) return "RATE";
            if (delta.signum() <= 0) return null;
            if (i == rises) return "RISE";
        }
        return null;
    }

    public static BizException stage() {
        return new BizException(InspectionErrors.ANOMALY_STAGE);
    }

    public static List<String> actions(String status, boolean dual, boolean requested) {
        if (dual || requested) return List.of();
        return switch (status) {
            case "PENDING" -> List.of("to-repair", "onsite-fixed", "observe", "invalidate");
            case "OBSERVING" -> List.of("recheck-ok", "invalidate");
            default -> List.of();
        };
    }

    public static String transition(
            String from,
            String action,
            String comment,
            boolean photos,
            OffsetDateTime until,
            OffsetDateTime now) {
        if (!actions(from, false, false).contains(action)) throw stage();
        if (("onsite-fixed".equals(action) || "invalidate".equals(action))
                        && (comment == null || comment.isBlank())
                || "onsite-fixed".equals(action) && !photos
                || ("observe".equals(action)
                        ? until == null || !until.isAfter(now)
                        : until != null)) throw new BizException(InspectionErrors.EVIDENCE);
        return switch (action) {
            case "to-repair" -> "PENDING";
            case "observe" -> "OBSERVING";
            case "onsite-fixed", "recheck-ok" -> "CLOSED";
            case "invalidate" -> "INVALID";
            default -> throw stage();
        };
    }

    public static boolean newerWorkVersion(Integer previous, int version) {
        return version >= 0 && (previous == null || version > previous);
    }

    // 16 §4.1。工单转计划、隐患整改完成并不等同于销号。
    public static String response(String type, String status, boolean multiple) {
        if (multiple) return null;
        if ("CLOSED".equals(status) && Set.of("WO", "HAZARD").contains(type)) return "ELIMINATED";
        if ("WO".equals(type) && Set.of("REJECTED", "VOIDED", "CANCELLED").contains(status))
            return "PENDING";
        return null;
    }
}

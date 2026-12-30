package com.plant.eam.specialty.domain;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import java.time.LocalDate;
import java.util.*;

public final class ComplianceRules {
    private ComplianceRules() {}

    public static LocalDate next(LocalDate day, LocalDate report, Integer months) {
        return report != null ? report : months == null ? null : day.plusMonths(months);
    }

    public static boolean remind(LocalDate today, LocalDate due, List<Integer> days) {
        return days.stream().anyMatch(n -> today.plusDays(n).equals(due));
    }

    public static boolean active(String state) {
        return Set.of("RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED").contains(state);
    }

    public static boolean needsPool(boolean stop, UUID prior) {
        return stop && prior == null;
    }

    public static boolean block(boolean enabled, boolean approved, LocalDate due, LocalDate today) {
        return enabled && approved && due != null && today.isAfter(due);
    }

    public static boolean qualified(String result, String label) {
        return "QUALIFIED".equals(result)
                && ("QUALIFIED".equals(label) || "PERMITTED".equals(label));
    }

    public static boolean valid(
            boolean ready,
            String result,
            String label,
            LocalDate from,
            LocalDate until,
            LocalDate day) {
        return ready
                && qualified(result, label)
                && from != null
                && until != null
                && !day.isBefore(from)
                && !day.isAfter(until);
    }

    public static String decision(String result) {
        return switch (result) {
            case "PASS", "QUALIFIED", "DOWNGRADED", "SCRAPPED" -> "DONE";
            case "CONDITIONAL", "FAIL" -> "RECTIFY";
            default -> throw new BizException(CommonErrors.BAD_REQUEST);
        };
    }

    public static String shipping(String current, String action) {
        return switch (current + "/" + action) {
            case "DRAFT/send" -> "SENT";
            case "SENT/return" -> "RETURNED";
            case "RETURNED/close" -> "CLOSED";
            default -> throw new BizException(CommonErrors.VERSION_CONFLICT);
        };
    }

    public static List<UUID> ledgerIds(List<UUID> ids) {
        return ids.stream().distinct().toList();
    }
}

package com.plant.eam.hazard.domain;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

public final class GovernanceRules {
    private static final int PLAN_FIELD_COUNT = 5;
    private static final int LEVEL_BOUNDARY_COUNT = 3;
    private static final int MATRIX_DIMENSIONS = 2;

    private GovernanceRules() {}

    public static void check(boolean ok) {
        if (!ok) throw new BizException(CommonErrors.BAD_REQUEST);
    }

    public static String text(String s) {
        check(s != null && !s.isBlank());
        return s.strip();
    }

    public static List<String> criteria(List<String> codes) {
        check(codes != null && !codes.isEmpty() && new HashSet<>(codes).size() == codes.size());
        return codes.stream().map(GovernanceRules::text).sorted().toList();
    }

    public static void plan(List<String> fields, int files) {
        check(fields != null && fields.size() == PLAN_FIELD_COUNT && files > 0);
        fields.forEach(GovernanceRules::text);
    }

    public static boolean convertible(String status, OffsetDateTime when) {
        return "PENDING_RECTIFY".equals(status) && when != null;
    }

    public static String pending(boolean major) {
        return major ? "PENDING_EVALUATION" : "PENDING_ACCEPT";
    }

    public static String progress(
            UUID current, UUID target, int previous, int version, String state, boolean major) {
        if (current == null || !current.equals(target) || version <= previous) return null;
        return switch (state) {
            case "CLOSED" -> pending(major);
            case "VOIDED", "CANCELLED", "REJECTED", "CONVERTED" -> "PENDING_RECTIFY";
            default -> null;
        };
    }

    public static String outcome(boolean pass, String reason) {
        text(reason);
        return pass ? "CLOSED" : "PENDING_RECTIFY";
    }

    public static int days(OffsetDateTime due, OffsetDateTime now) {
        var zone = ZoneId.of("Asia/Shanghai");
        return Math.toIntExact(
                ChronoUnit.DAYS.between(
                        due.atZoneSameInstant(zone).toLocalDate(),
                        now.atZoneSameInstant(zone).toLocalDate()));
    }

    public static boolean charge(String category, UUID company) {
        check("BEHAVIOR".equals(category));
        return company != null;
    }

    public static boolean bonus(boolean enabled, boolean major, boolean credited) {
        return enabled && major && !credited;
    }

    public static BigDecimal adjust(BigDecimal next, BigDecimal current) {
        return next.subtract(current);
    }

    public static boolean reportable(int count, List<String> states) {
        return count > 0 && states.size() == count && states.stream().allMatch("CLOSED"::equals);
    }

    public record Score(BigDecimal value, String level) {}

    public static Score assess(
            List<List<BigDecimal>> allowed,
            List<BigDecimal> values,
            List<List<BigDecimal>> matrix,
            List<BigDecimal> limits) {
        check(
                allowed != null
                        && !allowed.isEmpty()
                        && values != null
                        && values.size() == allowed.size()
                        && limits.size() == LEVEL_BOUNDARY_COUNT
                        && limits.get(0).compareTo(limits.get(1)) < 0
                        && limits.get(1).compareTo(limits.get(2)) < 0);
        var score = BigDecimal.ONE;
        var indices = new ArrayList<Integer>();
        for (int i = 0; i < values.size(); i++) {
            var choices = allowed.get(i);
            var value = values.get(i);
            check(value != null && value.signum() > 0 && choices != null);
            int at = -1;
            for (int k = 0; k < choices.size(); k++)
                if (value.compareTo(choices.get(k)) == 0) at = k;
            check(at >= 0);
            indices.add(at);
            score = score.multiply(value);
        }
        if (matrix != null) {
            check(
                    indices.size() == MATRIX_DIMENSIONS
                            && matrix.size() == allowed.getFirst().size()
                            && matrix.stream()
                                    .allMatch(row -> row.size() == allowed.getLast().size()));
            score = matrix.get(indices.getFirst()).get(indices.getLast());
            check(score.signum() > 0);
        }
        int rank = 0;
        for (var limit : limits) if (score.compareTo(limit) > 0) rank++;
        return new Score(score, List.of("LOW", "MEDIUM", "HIGH", "MAJOR").get(rank));
    }
}

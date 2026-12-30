package com.plant.eam.project.domain;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public final class ProjectRules {
    private ProjectRules() {}

    public static final List<String> STAGES =
            List.of(
                    "APPLY",
                    "APPROVAL",
                    "DESIGN",
                    "TENDER",
                    "PREPARE",
                    "EXECUTE",
                    "MID_ACCEPT",
                    "FINAL_ACCEPT",
                    "HANDOVER",
                    "POST_EVAL");

    public static String next(List<String> stages, String current) {
        int n = stages.indexOf(current);
        if (n < 0 || n + 1 == stages.size()) throw new IllegalStateException("阶段配置不完整");
        return stages.get(n + 1);
    }

    public static boolean ready(
            boolean required, boolean approved, int review, int technical, int safety) {
        return (!required || approved) && review > 0 && review == technical && review == safety;
    }

    public static boolean admitted(boolean valid, boolean blocked) {
        return valid && !blocked;
    }

    public static BigDecimal total(List<BigDecimal> values) {
        return values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public static boolean signable(String kind, boolean photo, boolean ink, boolean valid) {
        return "EX_PAD".equals(kind) && photo && ink && valid;
    }

    public static boolean bound(UUID expected, UUID actual, int version, int supplied) {
        return expected != null && expected.equals(actual) && version == supplied;
    }
}

package com.plant.eam.report.domain;

import com.plant.eam.report.api.TrialApi.ManualEntry;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;

public final class ReviewPolicy {
    private ReviewPolicy() {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ReportTarget")
    public record Target(int year, String direction, BigDecimal value, int version) {
        public Boolean missed(int period, BigDecimal actual) {
            if (year != period || actual == null || value == null) return null;
            return "HIGHER".equals(direction)
                    ? actual.compareTo(value) < 0
                    : actual.compareTo(value) > 0;
        }
    }

    public static boolean sameFills(Map<UUID, Integer> actual, Map<UUID, Integer> expected) {
        return actual.equals(expected);
    }

    public static boolean writable(boolean periodLocked, List<ManualEntry> fills) {
        return !periodLocked && fills.stream().noneMatch(ManualEntry::locked);
    }

    public static boolean publishable(String status, boolean identical, boolean complete) {
        return "APPROVED".equals(status) && identical && complete;
    }

    public static String mode(UUID project) {
        return project == null ? "NORMAL" : "TURNAROUND";
    }

    public static String digest(Map<String, String> data) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            new TreeMap<>(data)
                    .forEach(
                            (k, v) -> {
                                var bytes =
                                        (k.length() + ":" + k + v.length() + ":" + v)
                                                .getBytes(StandardCharsets.UTF_8);
                                hash.update(bytes);
                            });
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // 19 §2–4 未决口径仅可试算。独立原件计数不替代考核指标。
    public static boolean approved(String code) {
        return Set.of(
                        "WO_COUNT",
                        "ACCEPTANCE_ROUNDS",
                        "PART_LINES",
                        "ANOMALIES",
                        "INST_USAGE_RATE",
                        "INST_CONTROL_RATE",
                        "SE_ON_TIME_RATE",
                        "SV_ON_TIME_RATE",
                        "METER_ON_TIME_RATE",
                        "EXEC_COMPLETED",
                        "EXEC_RESPONSE",
                        "EXEC_FINISH",
                        "EXEC_HOURS",
                        "EXEC_RATING",
                        "EXEC_REWORK",
                        "MAINT_COST",
                        "HAZARD_COUNT",
                        "ENTRY_COUNT",
                        "VISITORS",
                        "CONTRACTOR_ONSITE")
                .contains(code);
    }

    public static String dimension(UUID unit, String specialty, UUID executor) {
        return (unit == null ? "" : "unit=" + unit + ";")
                + (specialty == null ? "" : "spec=" + specialty.length() + ":" + specialty + ";")
                + (executor == null ? "" : "executor=" + executor + ";");
    }

    public static String calculationKey(UUID who, UUID owner, String specialty, String domain) {
        return digest(
                Map.of(
                        "actor",
                        who.toString(),
                        "owner",
                        owner.toString(),
                        "specialty",
                        specialty,
                        "domain",
                        domain));
    }
}

package com.plant.eam.specialty.domain;

import java.time.*;
import java.util.*;

public final class EnergySequence {
    private EnergySequence() {}

    public static boolean restorable(boolean allClosed, boolean authorized, boolean cleared) {
        return allClosed && authorized && cleared;
    }

    public static List<String> steps(String kind, List<String> reviews, List<String> operations) {
        var sequence = new ArrayList<String>();
        sequence.add("request");
        switch (kind) {
            case "POWER" ->
                    sequence.addAll(
                            List.of(
                                    "impact",
                                    "approve",
                                    "disconnect",
                                    "test",
                                    "tag",
                                    "confirm",
                                    "verify",
                                    "restore-request",
                                    "restore-impact",
                                    "restore-approve",
                                    "energize",
                                    "receipt"));
            case "INTERLOCK" -> {
                if (reviews == null || reviews.isEmpty())
                    throw new IllegalArgumentException("缺联锁审批依据");
                sequence.addAll(reviews);
                sequence.addAll(
                        List.of(
                                "bypass",
                                "restore-request",
                                "restore-approve",
                                "restore",
                                "receipt"));
            }
            case "TEMP", "VALVE" ->
                    sequence.addAll(
                            List.of(
                                    "approve",
                                    "execute",
                                    "verify",
                                    "restore-request",
                                    "restore-approve",
                                    "restore",
                                    "receipt"));
            case "WORK" -> {
                sequence.add("issue");
                addItems(sequence, operations, "measure");
                sequence.addAll(List.of("permit", "restore-request", "end", "receipt"));
            }
            case "SWITCH" -> {
                sequence.addAll(List.of("command", "watch"));
                addItems(sequence, operations, "operate");
                sequence.addAll(List.of("verify", "restore-request", "end", "receipt"));
            }
            default -> throw new IllegalArgumentException("未知关联类型");
        }
        return List.copyOf(sequence);
    }

    private static void addItems(List<String> sequence, List<String> ops, String name) {
        if (ops == null || ops.isEmpty() || ops.stream().anyMatch(s -> s == null || s.isBlank()))
            throw new IllegalArgumentException("缺少逐项清单");
        for (int n = 1; n <= ops.size(); n++) sequence.add(name + "-" + n);
    }
}

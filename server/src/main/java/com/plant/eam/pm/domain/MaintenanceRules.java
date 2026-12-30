package com.plant.eam.pm.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

public final class MaintenanceRules {
    private MaintenanceRules() {}

    public record Job(
            UUID id,
            UUID equipment,
            String point,
            LocalDate due,
            String stop,
            boolean condition,
            boolean statutory,
            String constraint) {}

    public static boolean runnable(String status) {
        return "RUNNING".equals(status) || "STANDBY".equals(status);
    }

    public static boolean overrides(
            String point, String name, String otherPoint, String otherName) {
        return Objects.equals(point, otherPoint) && name.equals(otherName);
    }

    public static String destination(boolean condition, boolean repair, String stop) {
        if (condition && repair) return "REVIEW";
        return stop == null ? "READY" : "BACKLOG";
    }

    // B05 §3.3 只比较窗口首项，禁止相邻日期传递合并。
    public static List<List<Job>> groups(List<Job> jobs, int days) {
        List<List<Job>> result = new ArrayList<>();
        for (var j :
                jobs.stream()
                        .filter(v -> v.stop() == null)
                        .sorted(Comparator.comparing(Job::due))
                        .toList()) {
            List<Job> match = null;
            if (!j.condition() && !j.statutory())
                for (var group : result) {
                    var f = group.getFirst();
                    if (!f.condition()
                            && !f.statutory()
                            && f.equipment().equals(j.equipment())
                            && Objects.equals(f.point(), j.point())
                            && Objects.equals(f.constraint(), j.constraint())
                            && !j.due().isAfter(f.due().plusDays(days))) {
                        match = group;
                        break;
                    }
                }
            if (match == null) {
                match = new ArrayList<>();
                result.add(match);
            }
            match.add(j);
        }
        return result;
    }

    public static boolean changeAllowed(
            boolean statutory, boolean condition, int linked, int selected, boolean executed) {
        return !statutory && !condition && !executed && linked == selected && selected > 0;
    }

    public static boolean editable(String status, int actual, int expected, boolean approved) {
        return actual == expected && (approved ? "RELEASED" : "DRAFT").equals(status);
    }

    public static <T> List<T> frozen(List<T> items) {
        return List.copyOf(items);
    }

    public static BigDecimal total(List<BigDecimal> amounts) {
        return amounts.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public static String shortageStatus() {
        return "待核";
    }

    public static boolean parallel(Collection<UUID> assets, int limit) {
        return new HashSet<>(assets).size() > limit;
    }

    public static boolean overload(List<BigDecimal> hours, BigDecimal limit) {
        return total(hours).compareTo(limit) > 0;
    }

    public static String oilType(boolean change) {
        return change ? "LUBE_CHANGE" : "LUBE_REFILL";
    }

    public static boolean matches(String tag, String read, UUID device, UUID original) {
        return tag != null
                && !tag.isBlank()
                && tag.equalsIgnoreCase(read)
                && device != null
                && device.equals(original);
    }

    public static boolean completes(UUID assigned, UUID order, String status) {
        return order != null && order.equals(assigned) && "CLOSED".equals(status);
    }
}

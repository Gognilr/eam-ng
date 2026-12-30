package com.plant.eam.project.domain;

import com.plant.eam.project.api.Turnaround.*;
import com.plant.eam.specialty.api.ProfessionalEvidenceApi.Conclusion;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;

public final class Overhaul {
    private Overhaul() {}

    public static BigDecimal changeRate(int baseline, int applied) {
        return baseline == 0
                ? null
                : BigDecimal.valueOf(applied)
                        .movePointRight(2)
                        .divide(BigDecimal.valueOf(baseline), 2, RoundingMode.HALF_UP);
    }

    public static boolean generatable(boolean frozen, String status) {
        return frozen && "INCLUDED".equals(status);
    }

    public static long completed(List<UUID> items) {
        return items.stream().distinct().count();
    }

    public static boolean reset(String state, UUID confirmation) {
        return confirmation != null && ("REMOVED".equals(state) || "RETAINED".equals(state));
    }

    public static boolean cleared(List<Finding> issues) {
        return issues.stream().noneMatch(v -> v.before && (v.closedBy == null || v.proof == null));
    }

    public static boolean complete(List<String> required, List<String> supplied) {
        return !required.isEmpty() && supplied.containsAll(required);
    }

    public static boolean qualified(Conclusion row) {
        return row != null
                && row.current()
                && row.revision() != null
                && row.installation() != null
                && row.observed() != null
                && "PASS".equals(row.result())
                && row.order() == null
                && ("CLOSED".equals(row.status()) || "PLANNED".equals(row.status()))
                && row.report() != null
                && row.reportNo() != null
                && !row.reportNo().isBlank();
    }

    private static int offset(TaskPlan predecessor, Dependency edge) {
        return Math.addExact("FS".equals(edge.relation()) ? predecessor.days() : 0, edge.lag());
    }

    // B09 3.3 每条边限定后继最早开始，反向从统一完工点求最晚开始。
    public static Map<UUID, TaskWindow> plan(List<TaskPlan> tasks, List<Dependency> edges) {
        var nodes = new LinkedHashMap<UUID, TaskPlan>();
        var degree = new LinkedHashMap<UUID, Integer>();
        var children = new HashMap<UUID, List<Dependency>>();
        var earliest = new HashMap<UUID, Integer>();
        for (var t : tasks) {
            if (t == null || t.order() == null || t.days() <= 0 || nodes.put(t.order(), t) != null)
                throw new IllegalArgumentException("工单重复或工期无效");
            degree.put(t.order(), 0);
            children.put(t.order(), new ArrayList<>());
            earliest.put(t.order(), 0);
        }
        var unique = new HashSet<Dependency>();
        for (var e : edges) {
            if (e == null
                    || !nodes.containsKey(e.from())
                    || !nodes.containsKey(e.to())
                    || !unique.add(e)
                    || e.lag() < 0
                    || !("FS".equals(e.relation()) || "SS".equals(e.relation())))
                throw new IllegalArgumentException("关系或延迟无效");
            children.get(e.from()).add(e);
            degree.merge(e.to(), 1, Integer::sum);
        }
        var queue = new ArrayDeque<UUID>();
        degree.forEach(
                (k, v) -> {
                    if (v == 0) queue.add(k);
                });
        var sequence = new ArrayList<UUID>();
        int finish = 0;
        while (!queue.isEmpty()) {
            var id = queue.remove();
            sequence.add(id);
            finish = Math.max(finish, Math.addExact(earliest.get(id), nodes.get(id).days()));
            for (var edge : children.get(id)) {
                earliest.merge(
                        edge.to(),
                        Math.addExact(earliest.get(id), offset(nodes.get(id), edge)),
                        Math::max);
                if (degree.merge(edge.to(), -1, Integer::sum) == 0) queue.add(edge.to());
            }
        }
        if (sequence.size() != tasks.size()) throw new IllegalArgumentException("计划出现环路");
        var result = new LinkedHashMap<UUID, TaskWindow>();
        for (var id : sequence.reversed()) {
            int latest = finish - nodes.get(id).days();
            for (var edge : children.get(id))
                latest =
                        Math.min(
                                latest,
                                result.get(edge.to()).latest() - offset(nodes.get(id), edge));
            result.put(id, new TaskWindow(earliest.get(id), latest, latest - earliest.get(id)));
        }
        return result;
    }

    private static class Sum {
        long days, actual, planned;

        void add(int duration, int percent, long elapsed) {
            days += duration;
            actual += (long) duration * percent;
            planned += Math.clamp(elapsed, 0, duration) * 100L;
        }

        WeightedProgress result() {
            if (days == 0) return null;
            return new WeightedProgress(
                    (double) actual / days,
                    (double) planned / days,
                    (double) (actual - planned) / days);
        }
    }

    public static Network progress(
            List<TaskPlan> tasks, List<Dependency> edges, Map<UUID, Integer> values, long elapsed) {
        var rows = plan(tasks, edges);
        var total = new Sum();
        var sums = new TreeMap<String, Sum>();
        var delayed = new ArrayList<UUID>();
        int days = 0;
        for (var t : tasks) {
            var w = rows.get(t.order());
            days = Math.max(days, w.earliest() + t.days());
            int actual = values.getOrDefault(t.order(), 0);
            long used = elapsed - w.earliest();
            sums.computeIfAbsent(t.group(), k -> new Sum()).add(t.days(), actual, used);
            total.add(t.days(), actual, used);
            if (w.slack() == 0 && (long) actual * t.days() < Math.clamp(used, 0, t.days()) * 100L)
                delayed.add(t.order());
        }
        var groups = new TreeMap<String, WeightedProgress>();
        sums.forEach((k, v) -> groups.put(k, v.result()));
        return new Network(rows, groups, total.result(), delayed, days);
    }

    public static boolean correctiveProof(Finding issue, UUID order, boolean bound, UUID subitem) {
        return bound && subitem == null && order != null && order.equals(issue.order);
    }
}

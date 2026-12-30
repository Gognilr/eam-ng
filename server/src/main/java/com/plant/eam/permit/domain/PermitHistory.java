package com.plant.eam.permit.domain;

import static com.plant.eam.permit.domain.PermitRules.*;

import com.plant.eam.permit.api.PermitModel.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

/** 分次读原签。换班、换人、暂停和超限均不继承原开工确认。 */
public final class PermitHistory {
    private PermitHistory() {}

    public static PermitLog last(PermitFile f, String action, String target) {
        for (var e : f.history.reversed())
            if (action.equals(e.action()) && (target == null || target.equals(e.input().target())))
                return e;
        return null;
    }

    public static boolean done(PermitFile f, String action, String target) {
        var e = last(f, action, target);
        return e != null && "PASS".equals(e.result());
    }

    public static boolean shiftDone(PermitFile f, String action, String target) {
        var e = last(f, action, target);
        return e != null && e.shift() == f.shift && "PASS".equals(e.result());
    }

    public static Set<UUID> members(PermitFile f) {
        return f.roster.stream().map(PermitPerson::person).collect(Collectors.toSet());
    }

    public static Set<UUID> signed(PermitFile f) {
        return f.history.stream()
                .filter(v -> v.shift() == f.shift && "brief".equals(v.action()))
                .map(v -> UUID.fromString(v.input().target()))
                .collect(Collectors.toSet());
    }

    public static Set<String> open(PermitFile f, String in, String out) {
        var set = new HashSet<String>();
        for (var e : f.history) {
            if (in.equals(e.action())) set.add(e.input().target());
            if (out.equals(e.action())) set.remove(e.input().target());
        }
        return set;
    }

    public static Set<UUID> locks(PermitFile f) {
        return open(f, "personal-lock", "unlock").stream()
                .map(UUID::fromString)
                .collect(Collectors.toSet());
    }

    public static boolean emptied(PermitFile f) {
        return open(f, "enter", "exit").isEmpty() && open(f, "tool-in", "tool-out").isEmpty();
    }

    public static boolean closed(PermitFile f) {
        return FINISHED.contains(f.status) && !f.frozen;
    }

    public static boolean authorized(PermitFile f) {
        return closed(f)
                && ("RETURNED".equals(f.status)
                        || done(f, "authorize", null)
                        || done(f, "external-close", null));
    }

    public static boolean actual(PermitFile f) {
        return closed(f)
                && locks(f).isEmpty()
                && f.plan.points().stream()
                        .allMatch(
                                p ->
                                        !done(f, "lock", p.point())
                                                || done(f, "release", p.point())
                                                        && done(f, "review-release", p.point())
                                                        && f.history.indexOf(
                                                                        last(
                                                                                f, "release",
                                                                                p.point()))
                                                                < f.history.indexOf(
                                                                        last(
                                                                                f,
                                                                                "review-release",
                                                                                p.point())));
    }

    public static boolean freed(PermitFile f) {
        return actual(f)
                && (!done(f, "trial", null) || done(f, "trial-result", null))
                && (done(f, "external-close", null)
                        || f.plan.points().isEmpty()
                        || "RETURNED".equals(f.status)
                        || done(f, "released", null));
    }

    public static boolean liveShift(PermitFile f, Instant now) {
        var h = last(f, "handover", null);
        return h != null && h.shift() == f.shift && current(h.at(), now, f.shiftEnd);
    }

    public static boolean guarded(PermitFile f, Instant at) {
        return liveShift(f, at)
                && shiftDone(f, "guard", null)
                && fresh(f.guarded, at, f.policy.guard().get(f.tier));
    }

    public static boolean afterStop(PermitFile f, String action) {
        var e = last(f, action, null);
        return e != null
                && "PASS".equals(e.result())
                && f.paused != null
                && e.at().isAfter(f.paused);
    }

    public static PermitReading latest(PermitFile f, int index) {
        return f.readings.reversed().stream()
                .filter(v -> v.sample().index() == index)
                .findFirst()
                .orElse(null);
    }

    public static boolean overdue(PermitFile f, Instant at) {
        if (!"ACTIVE".equals(f.status)) return false;
        if (!guarded(f, at)) return true;
        for (int n = 0; n < f.plan.gases().size(); n++) {
            var p = f.plan.gases().get(n);
            var r = latest(f, n);
            if (r == null
                    || !r.valid()
                    || p.interval() != null && !fresh(r.sample().taken(), at, p.interval()))
                return true;
        }
        return false;
    }
}

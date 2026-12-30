package com.plant.eam.permit.domain;

import com.plant.eam.common.ErrorCode;
import com.plant.eam.common.api.BizException;
import com.plant.eam.permit.api.PermitModel.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;

public final class PermitRules {
    private PermitRules() {}

    public static final ZoneId SITE = ZoneId.of("Asia/Shanghai");
    public static final Set<String> FINISHED = Set.of("CANCELLED", "CLOSED", "RETURNED");

    public enum Refusal implements ErrorCode {
        BLOCKED;

        public String code() {
            return "PERMIT-001";
        }

        public String message() {
            return "{0}";
        }

        public HttpStatus status() {
            return HttpStatus.CONFLICT;
        }
    }

    public static BizException blocked(String why) {
        return new BizException(Refusal.BLOCKED, why);
    }

    public static void check(boolean yes, String why) {
        if (!yes) throw blocked(why);
    }

    public static boolean filled(String value) {
        return value != null && !value.isBlank();
    }

    public static LocalDate day(Instant at) {
        return at.atZone(SITE).toLocalDate();
    }

    public static boolean current(Instant at, Instant now, Instant end) {
        return at != null
                && end != null
                && now.isBefore(end)
                && !now.isBefore(at)
                && day(at).equals(day(now));
    }

    public static boolean measure(String choice, boolean critical, String reason) {
        return "YES".equals(choice) || !critical && "NO".equals(choice) && filled(reason);
    }

    public static boolean isolated(Set<String> required, Set<String> verified, boolean documents) {
        return documents && verified.containsAll(required);
    }

    public static boolean fresh(Instant taken, Instant at, int minutes) {
        return minutes > 0
                && taken != null
                && !taken.isAfter(at)
                && !taken.plus(Duration.ofMinutes(minutes)).isBefore(at);
    }

    public static boolean within(GasPlan g, BigDecimal reading, String unit, boolean meter) {
        return meter
                && reading != null
                && reading.signum() >= 0
                && g.unit().equals(unit)
                && (g.low() == null || reading.compareTo(g.low()) >= 0)
                && g.high() != null
                && reading.compareTo(g.high()) <= 0;
    }

    public static boolean admitted(
            boolean valid, boolean entered, boolean inside, boolean qualified) {
        return valid && entered && inside && qualified;
    }

    public static boolean approver(UUID person, UUID applicant, UUID guardian, boolean qualified) {
        return qualified && !person.equals(applicant) && !person.equals(guardian);
    }

    public static boolean writable(String status, String action, boolean live) {
        return !"edit".equals(action) && !FINISHED.contains(status) && live;
    }

    public static boolean briefed(Set<UUID> roster, Set<UUID> signed, boolean sameShift) {
        return sameShift && !roster.isEmpty() && signed.containsAll(roster);
    }

    public static String alarm(String state, boolean ok) {
        return ok ? state : "PAUSED";
    }

    public static boolean acceptVersion(String action, int input, int actual) {
        return actual == input || "stop".equals(action) && input >= 0 && input < actual;
    }

    public static boolean releasable(boolean authorized, Set<UUID> locked, boolean free) {
        return authorized && locked.isEmpty() && free;
    }

    public static boolean covers(
            List<Part> parts, Set<String> required, String state, boolean fresh) {
        return "ACTIVE".equals(state)
                && fresh
                && parts.stream().map(Part::type).toList().containsAll(required);
    }

    public static boolean modeAllowed(
            boolean enabled, String mode, boolean verified, boolean reconciled) {
        return verified && reconciled && (enabled ? "INTERNAL" : "EXTERNAL").equals(mode);
    }

    public static boolean usable(boolean blocked, LocalDate due, LocalDate today) {
        return !blocked && due != null && !due.isBefore(today);
    }

    public static boolean protectedSite(Set<UUID> sources, Set<UUID> reviewed) {
        return reviewed.containsAll(sources);
    }

    public static String tier(List<Part> parts) {
        return parts.stream()
                .map(Part::tier)
                .max(Comparator.comparingInt(List.of("B", "A", "SPECIAL")::indexOf))
                .orElseThrow();
    }

    public static Instant deadline(Instant end, List<Part> parts) {
        return parts.stream().map(Part::until).reduce(end, PermitRules::earlier);
    }

    public static Instant earlier(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    public static String partNo(String number, int n) {
        return number + "/" + String.format(Locale.ROOT, "%02d", n);
    }

    public static boolean blind(PermitPlan p) {
        return p.works().stream()
                .anyMatch(v -> "OPEN".equals(v.type()) && !"NORMAL".equals(v.grade()));
    }

    public static boolean has(PermitFile f, String type) {
        return f.parts.stream().anyMatch(p -> type.equals(p.type()));
    }

    public static UUID role(PermitFile f, String role) {
        var members =
                f.roster.stream()
                        .filter(p -> role.equals(p.role()))
                        .map(PermitPerson::person)
                        .distinct()
                        .toList();
        check(members.size() == 1, "请核实唯一的现场职责人 " + role);
        return members.getFirst();
    }

    public static List<Part> classify(PermitPlan p, PermitPolicy rules, String upgradedTier) {
        check(
                p.works() != null
                        && !p.works().isEmpty()
                        && p.works().size()
                                == p.works().stream().map(PermitWork::type).distinct().count(),
                "必须勾选全部适用类型，同类不得重复");
        var result = new ArrayList<Part>();
        for (var w : p.works()) {
            var key = w.type() + "." + w.grade();
            var grade = rules.tiers().get(key);
            check(
                    grade != null
                            && Set.of("SPECIAL", "A", "B").contains(grade)
                            && w.fields() != null
                            && rules.fields().get(w.type()).stream()
                                    .allMatch(k -> filled(w.fields().get(k))),
                    "分级或专项字段不完整");
            if ("LIFT".equals(w.type())) {
                var tonnes = quantity(w.fields().get("质量"));
                var expected =
                        tonnes.compareTo(rules.lift().get(1)) > 0
                                ? "L1"
                                : tonnes.compareTo(rules.lift().getFirst()) >= 0 ? "L2" : "L3";
                check(expected.equals(w.grade()) && !p.machines().isEmpty(), "吊装级别或机具不符");
            }
            if ("HEIGHT".equals(w.type())) quantity(w.fields().get("高度"));
            if ("HOT".equals(w.type()) && upgradedTier != null) {
                check(
                        "SPECIAL".equals(upgradedTier)
                                || "A".equals(upgradedTier) && !"SPECIAL".equals(grade),
                        "升级管理档次未核定或低于动火原档次");
                grade = upgradedTier;
            }
            int hours =
                    rules.limits()
                            .getOrDefault(
                                    key, rules.limits().getOrDefault(w.type(), rules.hours()));
            var until = earlier(p.end(), p.start().plus(Duration.ofHours(hours)));
            if (rules.shift().contains(w.type())) until = earlier(until, p.shiftEnd());
            var items = new ArrayList<>(rules.measures().get("COMMON"));
            items.addAll(rules.measures().get(w.type()));
            result.add(new Part(w.type(), w.grade(), grade, until, List.copyOf(items)));
        }
        if (blind(p)) check(p.blind() != null && filled(p.drawing()), "逐块逐动作关联位置图");
        var end = deadline(p.end(), result);
        if (result.stream().anyMatch(v -> Set.of("SPACE", "HOT").contains(v.type())))
            result.replaceAll(
                    v ->
                            "TEMP".equals(v.type())
                                    ? new Part(v.type(), v.grade(), v.tier(), end, v.measures())
                                    : v);
        return result;
    }

    private static BigDecimal quantity(String v) {
        try {
            var n = new BigDecimal(v);
            check(n.signum() > 0, "数值须大于零");
            return n;
        } catch (NumberFormatException ex) {
            throw blocked("请填写数值");
        }
    }

    public static List<String> steps(PermitFile f) {
        var list = new ArrayList<String>();
        list.add("commit");
        for (var part : f.parts) {
            var map = f.policy.approvals();
            for (String post :
                    map.getOrDefault(
                            part.type() + "." + part.grade(),
                            map.getOrDefault(part.type(), List.of())))
                list.add(part.type() + "." + post);
        }
        list.add("owner");
        if (!"B".equals(f.tier)) list.add("safety");
        if ("SPECIAL".equals(f.tier)) list.add("special");
        return list;
    }
}

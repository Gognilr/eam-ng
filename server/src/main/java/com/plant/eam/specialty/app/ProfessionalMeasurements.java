package com.plant.eam.specialty.app;

import static com.plant.eam.specialty.app.ComplianceStore.*;
import static com.plant.eam.specialty.domain.ProfessionalRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.ProfessionalModel.*;
import com.plant.eam.specialty.spi.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProfessionalMeasurements {
    private final ProfessionalStore s;
    private final ComplianceStore store;
    private final RuleEngine rules;
    private final MeterValidityApi meters;
    private final BacklogApi backlog;
    private final QualificationApi qualifications;
    private final DataScopeChecker scope;
    private final RadiationApi radiation;

    public ProfessionalMeasurements(
            ProfessionalStore s,
            ComplianceStore store,
            RuleEngine rules,
            MeterValidityApi meters,
            BacklogApi backlog,
            QualificationApi qualifications,
            DataScopeChecker scope,
            RadiationApi radiation) {
        this.s = s;
        this.store = store;
        this.rules = rules;
        this.meters = meters;
        this.backlog = backlog;
        this.qualifications = qualifications;
        this.scope = scope;
        this.radiation = radiation;
    }

    private Map<String, Object> evaluate(SpecFile f, String rule, Map<String, Object> facts) {
        f.rule = rules.pin(List.of(rule)).get(rule);
        expect(f.rule != null);
        if (f.criticality != null) facts.put("equipment.criticality", f.criticality);
        return rules.evaluateAndLog(rule, f.rule, new Facts(facts), ProfessionalStore.DOC, f.id)
                .outputs();
    }

    private BigDecimal number(Map<String, Object> out, String field) {
        expect(out.get(field) instanceof Number);
        return new BigDecimal(out.get(field).toString());
    }

    public void checkSource(SpecFile f) {
        if ("RAD".equals(f.plan.kind)
                && radiation.nearby(f.location).stream()
                        .noneMatch(
                                r ->
                                        f.registration.equals(r.id())
                                                && f.plan.equipment.equals(r.equipment())
                                                && f.plan.code.equals(r.sourceNo())))
            throw missing();
    }

    public void baseline(SpecPlan p) {
        require(
                text(p.segment)
                        && text(p.unit)
                        && text(p.method)
                        && p.baseline != null
                        && !p.baseline.isAfter(store.today())
                        && p.minimum != null
                        && p.minimum.signum() > 0
                        && p.original != null
                        && p.original.compareTo(p.minimum) > 0);
    }

    private boolean thickness(SpecFile f, SpecInput c, LocalDate day) {
        var p = f.plan;
        require(
                p.segment.equals(c.segment)
                        && p.unit.equals(c.unit)
                        && p.method.equals(c.method)
                        && !day.isBefore(p.baseline)
                        && c.value != null
                        && c.value.signum() > 0);
        if ("COKE_DRUM".equals(p.area)) require(c.swell != null && text(c.point));
        // 首次采集或已缺失整个检测周期时重新积累相邻样本。
        boolean missingCycle = f.due != null && !day.isBefore(f.due.plusMonths(p.months));
        var sample =
                f.lastDate == null || missingCycle
                        ? null
                        : new Sample(p.segment, p.unit, p.method, f.lastDate, f.last);
        f.trend = trend(p, sample, day, c.value);
        f.last = c.value;
        f.lastDate = day;
        var facts = new HashMap<String, Object>();
        facts.put(
                "tml.thicknessMargin", c.value.divide(p.minimum, java.math.MathContext.DECIMAL128));
        if (f.trend != null && f.trend.life() != null)
            facts.put("tml.remainingLifeYears", f.trend.life());
        var out = evaluate(f, "SPEC_TML_ALERT", facts);
        var level = Objects.toString(out.get("level"), "");
        expect(Set.of("WARN", "ALARM", "NORMAL").contains(level));
        if ("NORMAL".equals(level)) return true;
        f.alert = level;
        f.suggestion = Objects.toString(out.get("suggestion"), "");
        return false;
    }

    private boolean ldar(SpecFile f, SpecInput c, LocalDate day, UUID revision) {
        var p = f.plan;
        require(
                Boolean.TRUE.equals(p.accessible)
                        && c.value != null
                        && c.value.signum() >= 0
                        && p.unit.equals(c.unit));
        boolean retest = "RETEST".equals(f.status);
        int first = 0, last = 0;
        if (!retest) {
            var facts = new HashMap<String, Object>();
            require(
                    java.util.Set.of("VOC", "OTHER")
                                    .contains(java.util.Objects.toString(p.medium, ""))
                            && java.util.Set.of("KEY", "GENERAL")
                                    .contains(java.util.Objects.toString(p.region, "")));
            facts.put("ldar.componentType", p.component);
            facts.put("ldar.medium", p.medium);
            facts.put("ldar.region", p.region);
            var out = evaluate(f, "SPEC_LDAR_THRESHOLD", facts);
            f.threshold = number(out, "thresholdPpm");
            first = number(out, "firstRepairDays").intValueExact();
            last = number(out, "finalRepairDays").intValueExact();
            expect(f.threshold.signum() > 0 && first > 0 && last >= first);
            f.firstDue = null;
            f.finalDue = null;
            f.firstRepair = null;
            f.repaired = null;
            f.leak = null;
            f.backlog = null;
        }
        f.last = c.value;
        f.lastDate = day;
        if (!leaks(c.value, f.threshold)) {
            if (retest) f.repaired = day;
            return true;
        }
        if (!retest) {
            f.leak = revision;
            f.firstDue = day.plusDays(first);
            f.finalDue = day.plusDays(last);
        }
        return false;
    }

    public void delay(SpecFile f, SpecInput c) {
        require(
                text(c.note)
                        && text(c.priority)
                        && text(c.stop)
                        && Set.of("UNIT", "SWITCH").contains(c.stop)
                        && c.hours != null
                        && c.hours.signum() > 0
                        && c.cost != null
                        && c.cost.signum() >= 0);
        var work =
                new PmModel.Work(
                        "泄漏修复 " + f.plan.code + " · " + c.note,
                        "ITEM",
                        c.stop,
                        c.hours,
                        c.cost,
                        List.of(),
                        List.of());
        f.backlog =
                backlog.add(
                        "LDAR", f.leak, new PmModel.Backlog(f.plan.equipment, work, c.priority));
        expect(f.backlog != null);
        f.status = "DELAYED";
    }

    public void rebase(SpecFile f, SpecInput c) {
        require(
                text(c.note)
                        && c.baseline != null
                        && (f.lastDate == null || !c.baseline.isBefore(f.lastDate)));
        var p = f.plan;
        p.segment = c.segment;
        p.unit = c.unit;
        p.method = c.method;
        p.baseline = c.baseline;
        p.original = c.original;
        p.minimum = c.minimum;
        baseline(p);
        f.lastDate = null;
        f.last = null;
        f.trend = null;
        f.result = null;
        f.observed = null;
        f.report = null;
        f.attachment = null;
        f.due = c.due;
        require(c.due != null && !c.due.isBefore(c.baseline));
    }

    public void radiation(SpecFile f, String action, SpecInput c, LocalDate day) {
        switch (action) {
            case "license" -> {
                require(
                        text(c.license)
                                && text(c.coverage)
                                && c.expires != null
                                && !c.expires.isBefore(day));
                f.license = c.license;
                f.licenseUntil = c.expires;
            }
            case "dose" -> {
                require(
                        c.person != null
                                && c.value != null
                                && c.value.signum() >= 0
                                && text(c.unit)
                                && c.expires != null
                                && !c.expires.isBefore(day));
                scope.requireRead("ORG_PERSON", c.person);
                expect(
                        qualifications.isValid(
                                c.person, "CERT_RADIATION", day, f.location, f.specialty));
            }
            case "source-state" -> {
                require(
                        text(c.note)
                                && text(c.conclusion)
                                && Set.of("IN_USE", "STORED", "RETURNED", "RETIRED")
                                        .contains(c.conclusion));
                if ("IN_USE".equals(c.conclusion))
                    expect(f.licenseUntil != null && !f.licenseUntil.isBefore(store.today()));
                f.radiationStatus = c.conclusion;
                if (Set.of("RETIRED", "RETURNED").contains(c.conclusion)) {
                    f.status = c.conclusion;
                    f.due = null;
                }
            }
            default -> throw conflict();
        }
    }

    public static boolean reported(SpecInput c) {
        require("PASS".equals(c.conclusion) || "FAIL".equals(c.conclusion));
        return "PASS".equals(c.conclusion);
    }

    public static void report(SpecInput c) {
        require(text(c.report) && c.attachment != null);
    }

    public void measure(SpecFile f, SpecInput c, LocalDate day, UUID revision) {
        var p = f.plan;
        boolean external = text(p.agency);
        if (external || "LIGHTNING".equals(p.kind)) report(c);
        if (external) require(p.agency.equals(c.agency));
        if (!"LDAR".equals(p.kind) && !"TML".equals(p.kind) && !"INTERLOCK".equals(p.kind)
                || external) require(text(c.note));
        if (c.instrument != null
                || Set.of("TML", "LDAR", "RAD", "LIGHTNING").contains(p.kind)
                || !external && Set.of("ELEC", "UPS").contains(p.kind)) {
            require(c.instrument != null);
            f.certificate = certificate(c.instrument, day, meters.check(c.instrument, day));
        } else f.certificate = null;
        f.tests = new ArrayList<>();
        f.alert = null;
        f.suggestion = null;
        boolean pass =
                switch (p.kind) {
                    case "ELEC", "LIGHTNING", "UPS" -> {
                        if (external && "ELEC".equals(p.kind)) yield reported(c);
                        boolean ok = passed(p.standards, c.readings);
                        for (int i = 0; i < p.standards.size(); i++) {
                            var item = p.standards.get(i);
                            var v = c.readings.get(i);
                            f.tests.add(
                                    new SpecTest(
                                            item.item(),
                                            v,
                                            item.unit(),
                                            passed(List.of(item), List.of(v))));
                        }
                        yield ok;
                    }
                    case "INTERLOCK" -> {
                        require(
                                c.checks != null
                                        && c.checks.size() == p.checklist.size()
                                        && c.checks.stream().allMatch(Objects::nonNull));
                        yield c.checks.stream().allMatch(Boolean.TRUE::equals);
                    }
                    case "TML" -> thickness(f, c, day);
                    case "LDAR" -> ldar(f, c, day, revision);
                    case "RAD" -> {
                        require(
                                text(c.point)
                                        && text(c.unit)
                                        && c.value != null
                                        && c.value.signum() >= 0);
                        yield reported(c);
                    }
                    default -> throw conflict();
                };
        if (!pass) require(text(c.note));
        f.result = pass ? "PASS" : f.alert == null ? "FAIL" : f.alert;
        f.observed = c.observed;
        f.report = c.report;
        f.attachment = c.attachment;
        f.round++;
        if (pass) {
            f.due = day.plusMonths(p.months);
            f.status = "PLANNED";
            f.finding = null;
            f.found = null;
            f.order = null;
        } else {
            f.finding = c.note;
            f.found = c.observed;
            f.order = null;
            f.status = "LDAR".equals(p.kind) ? f.backlog == null ? "OPEN" : "DELAYED" : "RECTIFY";
        }
    }
}

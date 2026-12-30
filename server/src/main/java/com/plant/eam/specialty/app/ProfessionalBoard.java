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
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.ProfessionalModel.*;
import com.plant.eam.specialty.spi.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProfessionalBoard {
    private final ProfessionalStore s;
    private final ComplianceStore store;
    private final ObjectProvider<InterlockServiceHistory> history;
    private final PermissionApi rights;

    private final com.plant.eam.moc.api.MocApi moc;

    public ProfessionalBoard(
            ProfessionalStore s,
            ComplianceStore store,
            ObjectProvider<InterlockServiceHistory> history,
            PermissionApi rights,
            com.plant.eam.moc.api.MocApi moc) {
        this.s = s;
        this.store = store;
        this.history = history;
        this.rights = rights;
        this.moc = moc;
    }

    public List<String> actions(SpecFile f) {
        var list = new ArrayList<String>();
        if (!s.writable(f)) return list;
        var k = f.plan.kind;
        var actor = store.actor();
        boolean execute = s.may(k, false) && store.has(actor.id(), "compliance:execute");
        if (k.equals("RELAY")) {
            if (!s.may(k, false)) return list;
            switch (f.status) {
                case "REGISTERED", "VERIFIED", "REJECTED" -> list.add("draft");
                case "DRAFT" -> list.add("submit");
                case "ISSUED" -> list.add("execute");
                case "EXECUTED" -> {
                    if (!actor.id().equals(f.executor)) list.add("verify");
                }
                default -> {}
            }
        } else if (Set.of("WELD", "NDT").contains(k)) {
            boolean weld = "WELD".equals(k);
            boolean request = s.may("NDT", true), record = s.may("NDT", false);
            switch (f.status) {
                case "REGISTERED" -> {
                    if (weld && execute) list.add("weld");
                    if (!weld && request) list.add("commission");
                }
                case "WELDED" -> {
                    if (request) list.add("commission");
                }
                case "DRAFT" -> {
                    if (request) list.add("issue");
                }
                case "ISSUED", "REPAIRED" -> {
                    if (record && (!Boolean.TRUE.equals(f.plan.heatRequired) || text(f.heat)))
                        list.add("test");
                }
                case "TESTING" -> {
                    if (record) list.add("report");
                }
                case "RECTIFY" -> {
                    if (execute) list.add("repair");
                }
                case "REPORTED" -> {
                    if (request) list.add("close");
                }
                default -> {}
            }
            if (weld
                    && execute
                    && !text(f.heat)
                    && Set.of("WELDED", "DRAFT", "ISSUED", "REPAIRED").contains(f.status))
                list.add("heat");
        } else {
            if (actor.deviceId() == null
                    && k.equals("INTERLOCK")
                    && s.may(k, true)
                    && s.has("moc:moc:view")) {
                if (!f.pending && s.has("moc:moc:apply")) list.add("request-change");
                if (f.pending) {
                    var status =
                            moc.status(
                                    f.moc,
                                    new com.plant.eam.moc.api.MocApi.CreateMocCmd(
                                            "INTERLOCK", f.id, f.originVersion),
                                    f.id);
                    if (status.permitted()) list.add("apply-change");
                    else if (Set.of("REJECTED", "CANCELLED").contains(status.state()))
                        list.add("withdraw-change");
                }
            }
            if ("PLANNED".equals(f.status)) {
                if (execute && (!"LDAR".equals(k) || Boolean.TRUE.equals(f.plan.accessible)))
                    list.add("record");
                if (k.equals("TML") && s.may(k, true)) list.add("rebase");
            }
            if (k.equals("UPS") && execute) list.add("battery");
            if (k.equals("RAD") && execute && !Set.of("RETIRED", "RETURNED").contains(f.status))
                list.addAll(List.of("license", "dose", "source-state"));
            if ("RECTIFY".equals(f.status) && execute) {
                if (f.order == null && s.has("maint:wo:create") && s.has("maint:wo:view"))
                    list.add("order");
                if (f.order == null) list.add("repair");
                else list.add("recheck");
            }
            if (Set.of("OPEN", "DELAYED").contains(f.status) && execute) {
                if (f.backlog == null && s.has("pm:backlog:edit") && s.has("pm:backlog:view"))
                    list.add("delay");
                list.add("repair");
            }
            if ("RETEST".equals(f.status) && execute) list.add("recheck");
        }
        return list;
    }

    public SpecDetail detail(UUID id) {
        var f = s.get(id, false);
        return new SpecDetail(f, s.entries(id, null), actions(f));
    }

    public List<String> registration() {
        var user = store.actor();
        if (!store.has(user.id(), "compliance:edit")) return List.of();
        return ProfessionalStore.KINDS.stream().filter(k -> s.may(k, true)).toList();
    }

    private Boolean service(SpecFile f, OffsetDateTime at) {
        var source = history.getIfUnique();
        if (source == null) return null;
        var proof = source.at(f.id, at).orElse(null);
        if (proof == null || proof.intervals() == null) return null;
        return inService(
                at,
                proof.commissioned(),
                proof.intervals().stream()
                        .map(i -> new Outage(i.removed(), i.restored()))
                        .toList());
    }

    private static final class Counts {
        int ok, total, unknown;

        void add(Boolean value) {
            total++;
            if (value == null) unknown++;
            else if (value) ok++;
        }
    }

    private record Group(String kind, String name) {}

    private Counts group(Map<Group, Counts> groups, String kind, String name) {
        return groups.computeIfAbsent(new Group(kind, name), k -> new Counts());
    }

    public SpecBoard board(OffsetDateTime at) {
        store.web("compliance:view");
        var time = at == null ? store.now() : at;
        require(!time.isAfter(store.now()));
        var rows = s.list();
        var groups = new LinkedHashMap<Group, Counts>();
        for (var f : rows) {
            if (f.created.isAfter(time) && "INTERLOCK".equals(f.plan.kind)) continue;
            switch (f.plan.kind) {
                case "INTERLOCK" -> {
                    var count = group(groups, "SERVICE", Objects.toString(f.unit, "装置待核"));
                    if (Boolean.TRUE.equals(f.plan.required)) count.add(service(f, time));
                }
                case "WELD" -> {
                    if (f.firstPass != null) {
                        group(groups, "WELDER", f.welder.toString()).add(f.firstPass);
                        group(groups, "ORG", f.weldOrg.toString()).add(f.firstPass);
                    }
                }
                case "LDAR" -> {
                    String key = f.unit + " / " + f.plan.component;
                    if (f.observed != null) group(groups, "LEAK", key).add("FAIL".equals(f.result));
                    var samples = s.entries(f.id, null);
                    for (var e : samples) {
                        var v = e.snapshot();
                        if (v.leak == null || !e.id().equals(v.leak)) continue;
                        group(groups, "ON_TIME", key).add(onTime(samples, v, store.now()));
                    }
                }
                default -> {}
            }
        }
        var rates = new ArrayList<SpecRate>();
        groups.forEach(
                (g, n) ->
                        rates.add(
                                new SpecRate(
                                        g.kind,
                                        g.name,
                                        n.ok,
                                        n.total,
                                        n.unknown == 0 ? rate(n.ok, n.total) : null,
                                        n.unknown)));
        return new SpecBoard(rows, registration(), rates, time);
    }

    private Boolean onTime(List<SpecEntry> entries, SpecFile leak, OffsetDateTime at) {
        var end =
                entries.stream()
                        .filter(e -> !e.at().isAfter(at) && leak.leak.equals(e.snapshot().leak))
                        .map(SpecEntry::snapshot)
                        .findFirst()
                        .orElse(null);
        if (end == null || end.backlog != null) return null;
        if (end.repaired == null)
            return at.atZoneSameInstant(ZONE).toLocalDate().isAfter(leak.finalDue)
                    ? Boolean.FALSE
                    : null;
        return end.firstRepair != null
                && !end.firstRepair.isAfter(leak.firstDue)
                && !end.repaired.isAfter(leak.finalDue);
    }
}

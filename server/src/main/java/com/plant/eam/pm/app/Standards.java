package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;
import static com.plant.eam.pm.domain.MaintenanceRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.schedule.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class Standards {
    private final PmStore s;
    private final AssetReferenceLockApi locks;
    private final MaintenanceAssetApi assets;
    private final ScheduleApi calendar;
    private final ObjectMapper json;
    private final OrgQueryApi org;

    public Standards(
            PmStore s,
            AssetReferenceLockApi locks,
            MaintenanceAssetApi assets,
            ScheduleApi calendar,
            ObjectMapper json,
            OrgQueryApi org) {
        this.s = s;
        this.locks = locks;
        this.assets = assets;
        this.calendar = calendar;
        this.json = json;
        this.org = org;
    }

    public Row define(Standard spec) {
        var actor = s.require("std:edit");
        var c = locks.lockClass(spec.classification(), true);
        check(spec.firstDate() != null || spec.firstHours() != null || spec.checkItem() != null);
        check((spec.firstHours() != null) == (spec.runtimeHours() != null));
        check((spec.firstDate() != null) == (spec.interval() != null || spec.month() != null));
        check((spec.interval() == null) == (spec.unit() == null));
        check(
                spec.month() == null
                        || spec.interval() == null
                                && spec.month() == spec.firstDate().getMonthValue()
                                && "FIXED".equals(spec.mode()));
        check(!spec.statutory() || "FIXED".equals(spec.mode()));
        check(
                spec.checkItem() == null
                        ? spec.severity() == null
                        : Set.of("ALARM", "WARN", "URGENT").contains(spec.severity()));
        check(spec.post() == null || org.activePost(spec.post()));
        var e = spec.equipment() == null ? null : locks.lockEquipment(spec.equipment());
        if (e != null) check(e.classId().equals(c.id()));
        var owner =
                e == null
                        ? new Owner(s.own().org(), c.specialtyCode(), c.domainCode(), null, null)
                        : of(e);
        var key =
                s.encode(
                        Arrays.asList(c.id(), spec.equipment(), spec.point(), spec.work().title()));
        var row =
                s.add(
                        "STANDARD",
                        owner,
                        c.id(),
                        key,
                        spec.work().title(),
                        "ACTIVE",
                        spec,
                        spec.firstDate(),
                        null,
                        spec.firstHours(),
                        actor);
        s.guard(row, true);
        if (e != null) assign(row, e);
        return row;
    }

    public Row apply(UUID standard, UUID equipment) {
        s.require("std:edit");
        var row = s.get("STANDARD", standard, true);
        var e = locks.lockEquipment(equipment);
        expect(e.classId().equals(row.parent()) && row.is("ACTIVE") && row.equipment() == null);
        var result = assign(row, e);
        s.guard(result, true);
        return result;
    }

    @org.springframework.modulith.events.ApplicationModuleListener
    public void created(EquipmentCreated event) {
        if (!locks.lockCreation(event)) return;
        for (var row : s.rows("STANDARD", event.classId()))
            if (row.is("ACTIVE")
                    && row.equipment() == null
                    && s.active(row.author())
                    && s.has(row.author(), "std:edit"))
                assets.locked(row.author(), event.equipmentId())
                        .filter(e -> e.ownerOrgId() != null)
                        .filter(e -> s.allows(row.author(), "APPLICATION", e.id(), of(e), true))
                        .ifPresent(e -> assign(row, e));
    }

    private Row assign(Row row, EquipmentRef e) {
        var spec = s.body(row, Standard.class);
        s.mutex("assign/" + e.id());
        for (var existing : s.rows("APPLICATION", null)) {
            if (!e.id().equals(existing.equipment()) || existing.is("REPLACED")) continue;
            var item = s.body(existing, Application.class);
            if (!overrides(item.point(), item.title(), spec.point(), row.title())) continue;
            if (existing.parent().equals(row.id()) || spec.equipment() == null) return existing;
            expect(
                    !item.standard().statutory()
                            && s.rows("DUE", existing.id()).stream()
                                    .allMatch(v -> v.is("DONE") || v.is("SKIPPED")));
            if (item.rule() != null) calendar.pause(item.rule(), "单机覆盖");
            s.state(existing, "REPLACED", row.author());
        }
        boolean time = spec.firstDate() != null, hours = spec.firstHours() != null;
        var state = runnable(e.useStatus()) ? "ACTIVE" : "PAUSED";
        var application =
                s.add(
                        "APPLICATION",
                        of(e),
                        row.id(),
                        row.id() + "/" + e.id(),
                        row.title(),
                        state,
                        new Application(spec.point(), row.title(), spec, null, false),
                        spec.firstDate(),
                        null,
                        spec.firstHours(),
                        row.author());
        if (!time && !hours) return application;
        String kind = time ? (hours ? "TIME_OR_RUNTIME" : "TIME") : "RUNTIME";
        var rule =
                calendar.upsertRule(
                        new RecurrenceRuleSpec(
                                "PM_ITEM",
                                application.id(),
                                "EQUIPMENT",
                                e.id(),
                                kind,
                                spec.mode(),
                                spec.interval(),
                                spec.unit(),
                                spec.month() == null
                                        ? null
                                        : json.valueToTree(Map.of("months", List.of(spec.month()))),
                                spec.runtimeHours(),
                                null,
                                null,
                                spec.firstDate(),
                                spec.firstDate(),
                                spec.firstHours(),
                                application.is("PAUSED"),
                                application.is("PAUSED") ? "设备停用" : null,
                                true));
        return s.save(
                application,
                state,
                new Application(spec.point(), row.title(), spec, rule, false),
                spec.firstDate(),
                null,
                null,
                null,
                row.author(),
                "bind");
    }

    @org.springframework.modulith.events.ApplicationModuleListener
    public void changed(EquipmentUseStatusChanged e) {
        for (var a : s.rows("APPLICATION", null))
            if (e.equipmentId().equals(a.equipment()) && !a.is("REPLACED")) {
                var row = s.raw("APPLICATION", a.id(), true);
                var actual = assets.locked(row.author(), e.equipmentId());
                change(row, s.body(row, Application.class).manual(), actual.orElse(null), null);
            }
    }

    public Row pause(UUID id, int version, boolean pause) {
        var who = s.require("std:edit");
        var row = s.get("APPLICATION", id, true);
        expect(version == row.version() && !row.is("REPLACED"));
        return change(row, pause, locks.lockEquipment(row.equipment()), who);
    }

    private Row change(Row row, boolean manual, EquipmentRef e, UUID actor) {
        var item = s.body(row, Application.class);
        var active =
                !manual
                        && e != null
                        && runnable(e.useStatus())
                        && e.classId().equals(item.standard().classification());
        String status = active ? "ACTIVE" : "PAUSED";
        if (row.is("REPLACED") || row.is(status) && manual == item.manual()) return row;
        if (item.rule() != null) {
            if (active) calendar.resume(item.rule());
            else calendar.pause(item.rule(), manual ? "人工暂停" : "设备暂停");
        }
        return s.save(
                row,
                status,
                new Application(item.point(), item.title(), item.standard(), item.rule(), manual),
                row.start(),
                row.end(),
                null,
                null,
                actor,
                status);
    }
}

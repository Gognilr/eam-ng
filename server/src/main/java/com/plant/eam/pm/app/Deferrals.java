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

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class Deferrals {
    private final PmStore s;
    private final DictionaryApi dict;
    private final EquipmentApi assets;
    private final MaintenanceOrderApi orders;
    private final GeneratedDueApi generated;
    private final ScheduleApi schedule;
    private final ReviewGate review;
    private final DueDesk desk;
    private final UserQueryApi users;
    private final OrgQueryApi org;
    private final NumberingApi numbers;

    public Deferrals(
            PmStore s,
            DictionaryApi dict,
            EquipmentApi assets,
            MaintenanceOrderApi orders,
            GeneratedDueApi generated,
            ScheduleApi schedule,
            ReviewGate review,
            DueDesk desk,
            UserQueryApi users,
            OrgQueryApi org,
            NumberingApi numbers) {
        this.s = s;
        this.dict = dict;
        this.assets = assets;
        this.orders = orders;
        this.generated = generated;
        this.schedule = schedule;
        this.review = review;
        this.desk = desk;
        this.users = users;
        this.org = org;
        this.numbers = numbers;
    }

    private List<Row> lock(Deferral cmd, UUID who, UUID request, boolean applying) {
        var ids = cmd.ids().stream().distinct().sorted().toList();
        check(ids.size() == cmd.ids().size());
        var rows = ids.stream().map(id -> s.raw("DUE", id, true)).toList();
        var first = rows.getFirst();
        var wo = first.order();
        var linked = wo == null ? 1 : s.byOrder(wo).size();
        var executed = wo != null && !orders.cancellable(wo, who);
        for (var row : rows) {
            if (!s.allows(who, "DUE", row.id(), row.owner(), true)) throw absent();
            var d = s.body(row, Due.class);
            expect(
                    Objects.equals(request, d.request())
                            && Objects.equals(wo, row.order())
                            && row.owner().equals(first.owner()));
            expect(
                    changeAllowed(
                            d.statutory(), d.anomaly() != null, linked, rows.size(), executed));
            expect(
                    Set.of("READY", "GENERATED", "BACKLOG", "DEFERRED", "OPEN")
                            .contains(row.status()));
            if (d.work() == null) {
                expect(
                        oilType(true).equals(d.type())
                                && "DEFER".equals(cmd.action())
                                && !row.start().isAfter(s.today()));
                if (!s.has(who, "lube:view") && !s.has(who, "lube:execute")) throw absent();
            } else if (!s.has(who, "due:view")) throw absent();
            if (d.backlog() != null)
                expect(
                        wo == null
                                && Set.of("PENDING", "DEFERRED")
                                        .contains(s.raw("BACKLOG", d.backlog(), true).status()));
            if (applying && cmd.until() != null)
                check(
                        cmd.until().isAfter(s.today())
                                && (row.start() == null || cmd.until().isAfter(row.start())));
        }
        return rows;
    }

    public Row request(Deferral cmd) {
        var actor = s.require("deferral:apply");
        check(("DEFER".equals(cmd.action())) == (cmd.until() != null));
        dict.requireEnabledForReference("PM_DEFER_REASON", cmd.reasonCode());
        var rows = lock(cmd, actor, null, true);
        var first = rows.getFirst();
        var e = assets.get(first.equipment());
        var request =
                s.add(
                        "PM_DEFERRAL",
                        first.owner(),
                        first.id(),
                        null,
                        numbers.next("PM_DEFERRAL", Map.of()) + " · " + first.title(),
                        "DRAFT",
                        cmd,
                        cmd.until(),
                        null,
                        null,
                        actor);
        for (var row : rows) {
            s.guard(row, true);
            var due = s.body(row, Due.class);
            s.save(
                    row,
                    row.status(),
                    with(due, request.id(), 0),
                    row.start(),
                    row.end(),
                    row.order(),
                    row.target(),
                    actor,
                    "request");
        }
        var facts = new HashMap<String, Object>();
        facts.put("deferral.kind", cmd.action());
        facts.put("standard.statutory", false);
        facts.put("equipment.specialtyCode", e.specialtyCode());
        if (e.criticality() != null) facts.put("equipment.criticality", e.criticality());
        facts.put(
                "deferral.days",
                cmd.until() == null
                        ? 0
                        : java.time.temporal.ChronoUnit.DAYS.between(
                                first.start() == null ? s.today() : first.start(), cmd.until()));
        return review.submit(request, "PM_DEFER_FLOW", facts);
    }

    private Due with(Due d, UUID request, int inc) {
        return new Due(
                d.scheduleId(),
                d.anomaly(),
                d.rule(),
                d.type(),
                d.point(),
                d.work(),
                d.post(),
                d.statutory(),
                d.deferrals() + inc,
                d.backlog(),
                d.procedure(),
                request);
    }

    public void resolve(Row request, boolean approved, UUID proof) {
        var input = s.body(request, Deferral.class);
        if (!approved) {
            for (var id : input.ids()) {
                var row = s.raw("DUE", id, true);
                var d = s.body(row, Due.class);
                if (request.id().equals(d.request()))
                    s.save(
                            row,
                            row.status(),
                            with(d, null, 0),
                            row.start(),
                            row.end(),
                            row.order(),
                            row.target(),
                            null,
                            "rejected");
            }
            return;
        }
        expect(s.active(request.author()) && s.has(request.author(), "deferral:apply"));
        var rows = lock(input, request.author(), request.id(), false);
        var wo = rows.getFirst().order();
        if (wo != null) orders.cancel(wo, request.author(), proof, input.reason());
        boolean skip = "SKIP".equals(input.action());
        for (var row : rows) {
            var d = s.body(row, Due.class);
            if (wo != null) generated.reopen(d.scheduleId(), "WO", wo);
            if (row.is("OPEN")) generated.reopen(d.scheduleId(), "LUBE_TASK", row.id());
            if (skip) {
                schedule.skip(d.scheduleId(), input.reason());
                desk.advance(row, d);
            } else schedule.defer(d.scheduleId(), input.until(), input.reason());
            if (d.backlog() != null)
                s.state(s.raw("BACKLOG", d.backlog(), true), skip ? "CANCELLED" : "DEFERRED", null);
            var value = with(d, null, skip ? 0 : 1);
            var changed =
                    s.save(
                            row,
                            skip ? "SKIPPED" : "DEFERRED",
                            value,
                            skip ? row.start() : input.until(),
                            null,
                            null,
                            row.target(),
                            null,
                            input.action());
            if (!skip && value.deferrals() >= s.parameter("defer-alert-count")) {
                for (var user : users.activeUsers())
                    if (user.orgUnitId() != null && org.hasTag(user.orgUnitId(), "EQUIP_MGMT"))
                        s.notice(changed, "due:view", "deferral.alert", "维护项目连续延期", user.id());
            }
        }
        s.state(request, "APPROVED", null);
    }
}

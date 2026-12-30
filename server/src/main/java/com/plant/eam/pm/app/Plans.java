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
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class Plans {
    private final PmStore s;
    private final NumberingApi numbers;
    private final AssetReferenceLockApi assets;
    private final InspectionAssetApi groups;
    private final Procedures procedures;
    private final MaintenanceOrderApi orders;
    private final OrderGeneration generation;
    private final OrgQueryApi org;
    private final ReviewGate gate;
    private final MaintenanceAssetApi background;

    public Plans(
            PmStore s,
            NumberingApi numbers,
            AssetReferenceLockApi assets,
            InspectionAssetApi groups,
            Procedures procedures,
            MaintenanceOrderApi orders,
            OrderGeneration generation,
            OrgQueryApi org,
            ReviewGate gate,
            MaintenanceAssetApi background) {
        this.background = background;
        this.s = s;
        this.numbers = numbers;
        this.assets = assets;
        this.groups = groups;
        this.procedures = procedures;
        this.orders = orders;
        this.generation = generation;
        this.org = org;
        this.gate = gate;
    }

    public Row create(Plan cmd) {
        var who = s.require("plan:compile");
        var start = cmd.start();
        boolean annual = cmd.type().equals("ANNUAL");
        check(start.getDayOfMonth() == 1 && (!annual || start.getMonthValue() == 1));
        var row =
                s.add(
                        "PLAN",
                        s.own(),
                        null,
                        null,
                        numbers.next("MAINT_PLAN", Map.of()) + " · " + cmd.title(),
                        "DRAFT",
                        cmd,
                        start,
                        (annual ? start.plusYears(1) : start.plusMonths(1)).minusDays(1),
                        null,
                        who);
        s.guard(row, true);
        return row;
    }

    public Row capacity(Capacity value) {
        var actor = s.require("plan:compile");
        check("ACTIVE".equals(org.unit(value.executor()).status()));
        var key = value.executor().toString();
        s.mutex("capacity/" + key);
        var previous = s.find("CAPACITY", key);
        if (previous.isPresent()) {
            var row = previous.get();
            s.guard(row, true);
            return s.save(row, row.status(), value, null, null, null, null, actor, "capacity");
        }
        var result =
                s.add(
                        "CAPACITY",
                        s.own(),
                        null,
                        key,
                        org.unit(value.executor()).name(),
                        "ACTIVE",
                        value,
                        null,
                        null,
                        null,
                        actor);
        s.guard(result, true);
        return result;
    }

    List<Row> lines(Row plan, boolean write) {
        var list = s.rows("ITEM", plan.id()).stream().filter(v -> !v.is("CANCELLED")).toList();
        list.forEach(row -> s.guard(row, write));
        return list;
    }

    public List<String> warnings(Row plan) {
        var result = new LinkedHashSet<String>();
        var chosen = lines(plan, false);
        var all =
                s.rows("ITEM", null).stream()
                        .filter(v -> !v.is("CANCELLED") && !v.is("DONE") && !v.is("SPLIT"))
                        .filter(
                                v ->
                                        v.parent().equals(plan.id())
                                                || s.raw("PLAN", v.parent(), false).is("RELEASED"))
                        .filter(v -> s.visible(v, false))
                        .toList();
        for (var row : chosen) {
            if (row.is("SPLIT")) continue;
            var item = s.body(row, ScheduleLine.class).item();
            var e = assets.lockEquipment(row.equipment());
            var group =
                    e.locationId() == null
                            ? null
                            : assets.lockLocation(e.locationId()).positionGroupId();
            var members = group == null ? null : groups.lockVisibleGroup(group);
            var cap =
                    s.find("CAPACITY", item.executor().toString())
                            .filter(v -> s.visible(v, false))
                            .map(v -> s.body(v, Capacity.class));
            if (cap.isEmpty()) result.add("未设置或无权读取执行单位日负荷");
            for (var day = row.start(); !day.isAfter(row.end()); day = day.plusDays(1)) {
                var hours = new ArrayList<BigDecimal>();
                var devices = new HashSet<UUID>();
                for (var line : all) {
                    if (day.isBefore(line.start()) || day.isAfter(line.end())) continue;
                    var data = s.body(line, ScheduleLine.class);
                    devices.add(line.equipment());
                    if (data.item().executor().equals(item.executor()))
                        hours.add(data.estimate().hours());
                }
                if (cap.isPresent() && overload(hours, cap.get().dailyHours()))
                    result.add(day + " · " + org.unit(item.executor()).name() + " 超出日负荷");
                if (members != null) {
                    var busy =
                            members.members().stream()
                                    .map(EquipmentRef::id)
                                    .filter(id -> devices.contains(id) || orders.inProgress(id))
                                    .toList();
                    if (parallel(busy, members.group().maxParallelMaint()))
                        result.add(day + " · " + members.group().code() + " 主备并修冲突");
                }
            }
        }
        return List.copyOf(result);
    }

    public Row item(UUID planId, int version, UUID id, Item cmd) {
        var actor = s.require("plan:compile");
        var plan = s.get("PLAN", planId, true);
        expect(editable(plan.status(), plan.version(), version, false));
        var line = prepare(plan, id, cmd, actor);
        var saved = store(plan, id, line, actor);
        s.state(plan, "DRAFT", actor);
        warnings(plan);
        return saved;
    }

    private ScheduleLine prepare(Row plan, UUID id, Item cmd, UUID who) {
        check(
                cmd != null
                        && !cmd.end().isBefore(cmd.start())
                        && !cmd.start().isBefore(plan.start())
                        && !cmd.end().isAfter(plan.end()));
        var e = assets.lockEquipment(cmd.equipment());
        check("ACTIVE".equals(org.unit(cmd.executor()).status()));
        if (id != null) {
            var old = s.get("ITEM", id, true);
            expect(
                    old.parent().equals(plan.id())
                            && old.is("PENDING")
                            && old.equipment().equals(e.id()));
            var before = s.body(old, ScheduleLine.class).item();
            expect(
                    Objects.equals(before.backlog(), cmd.backlog())
                            && Objects.equals(before.annual(), cmd.annual()));
        }
        if (cmd.backlog() != null) {
            s.require("backlog:edit");
            var b = s.get("BACKLOG", cmd.backlog(), true);
            expect(
                    e.id().equals(b.equipment())
                            && (b.is("PENDING") || id != null && id.equals(b.target())));
            if (b.key().startsWith("DUE/"))
                expect(s.body(s.raw("DUE", b.parent(), true), Due.class).request() == null);
            expect(cmd.work().stop() != null);
        }
        if (cmd.annual() != null) {
            var a = s.get("ITEM", cmd.annual(), true);
            var source = s.body(a, ScheduleLine.class).item();
            if (source.backlog() != null) {
                expect(cmd.backlog() == null && cmd.work().stop() != null);
                var inherited = s.get("BACKLOG", source.backlog(), true);
                expect(inherited.is("PLANNED") && a.id().equals(inherited.target()));
            }
            var annual = s.get("PLAN", a.parent(), false);
            expect(
                    annual.is("RELEASED")
                            && "ANNUAL".equals(s.body(annual, Plan.class).type())
                            && "MONTHLY".equals(s.body(plan, Plan.class).type())
                            && a.equipment().equals(e.id())
                            && annual.start().getYear() == plan.start().getYear()
                            && (a.is("PENDING") || id != null && id.equals(a.target())));
        }
        var proc = procedures.forOrder(who, e.classId(), cmd.work().level()).orElse(null);
        return new ScheduleLine(
                cmd,
                proc == null ? null : proc.id(),
                generation.estimate(
                        cmd.work(), proc == null ? null : s.body(proc, Procedure.class)));
    }

    private Row store(Row plan, UUID id, ScheduleLine line, UUID actor) {
        var cmd = line.item();
        if (id != null) {
            var v = s.raw("ITEM", id, true);
            expect(v.is("PENDING") && v.parent().equals(plan.id()));
            return s.save(
                    v, "PENDING", line, cmd.start(), cmd.end(), null, v.target(), actor, "edit");
        }
        var e = background.locked(actor, cmd.equipment()).orElseThrow(PmStore::absent);
        var row =
                s.add(
                        "ITEM",
                        of(e),
                        plan.id(),
                        null,
                        cmd.work().title(),
                        "PENDING",
                        line,
                        cmd.start(),
                        cmd.end(),
                        null,
                        actor);
        expect(s.allows(actor, "ITEM", row.id(), row.owner(), true));
        if (cmd.backlog() != null) {
            var b = s.raw("BACKLOG", cmd.backlog(), true);
            expect(
                    b.is("PENDING")
                            && s.has(actor, "backlog:edit")
                            && s.allows(actor, b.kind(), b.id(), b.owner(), true));
            if (b.key().startsWith("DUE/"))
                expect(s.body(s.raw("DUE", b.parent(), true), Due.class).request() == null);
            s.move(b, "PLANNED", null, row.id(), actor, "plan");
        }
        if (cmd.annual() != null) {
            var a = s.raw("ITEM", cmd.annual(), true);
            expect(a.is("PENDING") && s.allows(actor, a.kind(), a.id(), a.owner(), true));
            s.move(a, "SPLIT", null, row.id(), actor, "monthly");
        }
        return row;
    }

    public Row submit(UUID id, int version) {
        s.require("plan:compile");
        var plan = s.get("PLAN", id, true);
        expect(editable(plan.status(), plan.version(), version, false));
        var rows = lines(plan, true);
        check(!rows.isEmpty());
        warnings(plan);
        return gate.submit(
                plan,
                "PM_PLAN_FLOW",
                Map.of(
                        "plan.type",
                        s.body(plan, Plan.class).type(),
                        "plan.estCostTotal",
                        total(
                                rows.stream()
                                        .map(v -> s.body(v, ScheduleLine.class).estimate().cost())
                                        .toList())));
    }

    public void release(Row plan) {
        var actor = plan.author();
        expect(
                s.active(actor)
                        && s.has(actor, "plan:compile")
                        && s.allows(actor, "PLAN", plan.id(), plan.owner(), true));
        for (var item : s.rows("ITEM", plan.id())) {
            expect(s.allows(actor, "ITEM", item.id(), item.owner(), true));
            generation.machine(item, actor);
        }
        var result = s.state(plan, "RELEASED", null);
        s.notice(result, "plan:view", "plan.released", "检修计划已下达", plan.author());
    }

    public Row change(UUID id, Change cmd) {
        var actor = s.require("plan:compile");
        var plan = s.get("PLAN", id, true);
        expect(editable(plan.status(), plan.version(), cmd.version(), true));
        check("ADD".equals(cmd.type()) == (cmd.item() == null));
        var original = cmd.item() == null ? null : s.get("ITEM", cmd.item(), true);
        if (original != null) expect(original.parent().equals(id) && original.is("PENDING"));
        var line =
                "CANCEL".equals(cmd.type())
                        ? s.body(original, ScheduleLine.class)
                        : prepare(plan, cmd.item(), cmd.proposed(), actor);
        if ("DEFER".equals(cmd.type())) expect(line.item().start().isAfter(original.start()));
        var request =
                s.add(
                        "PLAN_CHANGE",
                        of(assets.lockEquipment(line.item().equipment())),
                        id,
                        null,
                        numbers.next("PLAN_CHANGE", Map.of()) + " · " + line.estimate().title(),
                        "DRAFT",
                        new Amendment(cmd, line),
                        null,
                        null,
                        null,
                        actor);
        return gate.submit(
                request,
                "PM_PLAN_CHANGE_FLOW",
                Map.of("change.type", cmd.type(), "item.maintLevel", line.item().work().level()));
    }

    public record Amendment(Change command, ScheduleLine line) {}

    public void apply(Row request) {
        var plan = s.raw("PLAN", request.parent(), true);
        var value = s.body(request, Amendment.class);
        var c = value.command();
        var actor = request.author();
        expect(
                s.active(actor)
                        && s.has(actor, "plan:compile")
                        && s.allows(actor, "PLAN", plan.id(), plan.owner(), true)
                        && editable(plan.status(), plan.version(), c.version(), true));
        if (c.item() != null) {
            var old = s.raw("ITEM", c.item(), true);
            expect(
                    old.is("PENDING")
                            && plan.id().equals(old.parent())
                            && s.allows(actor, "ITEM", old.id(), old.owner(), true));
        }
        if ("CANCEL".equals(c.type())) {
            var item = value.line().item();
            if (item.backlog() != null) {
                var backlog = s.raw("BACKLOG", item.backlog(), true);
                expect(
                        backlog.is("PLANNED")
                                && c.item().equals(backlog.target())
                                && s.has(actor, "backlog:edit")
                                && s.allows(actor, "BACKLOG", backlog.id(), backlog.owner(), true));
                s.move(backlog, "PENDING", null, null, actor, "release");
            }
            if (item.annual() != null) {
                var annual = s.raw("ITEM", item.annual(), true);
                expect(
                        annual.is("SPLIT")
                                && c.item().equals(annual.target())
                                && s.allows(actor, "ITEM", annual.id(), annual.owner(), true));
                s.move(annual, "PENDING", null, null, actor, "release");
            }
            s.state(s.raw("ITEM", c.item(), true), "CANCELLED", actor);
        } else store(plan, c.item(), value.line(), actor);
        s.state(plan, "RELEASED", actor);
        s.state(request, "APPLIED", null);
    }

    public Row close(UUID id, PmAction cmd) {
        var actor = s.require("plan:compile");
        var plan = s.get("PLAN", id, true);
        expect(
                plan.is("RELEASED")
                        && cmd.version() == plan.version()
                        && s.today().isAfter(plan.end()));
        var reasons = new HashMap<UUID, String>();
        for (var row : lines(plan, true))
            if (!row.is("DONE")) {
                check(
                        cmd.explanations() != null
                                && !cmd.explanations().getOrDefault(row.id(), "").isBlank());
                reasons.put(row.id(), cmd.explanations().get(row.id()));
            }
        return s.move(plan, "CLOSED", null, null, actor, s.encode(reasons));
    }

    public void auto(UUID id) {
        var line = s.raw("ITEM", id, true);
        var plan = s.raw("PLAN", line.parent(), true);
        if (plan.is("RELEASED")
                && line.is("PENDING")
                && !line.start().isAfter(s.today().plusDays(s.parameter("plan.wo-ahead-days"))))
            generation.issue(List.of(line), line.author());
    }
}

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
import com.plant.eam.inspection.api.MaintenanceInspectionApi;
import com.plant.eam.maint.api.*;
import com.plant.eam.maint.api.MaintenanceOrderApi.*;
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
public class OrderGeneration {
    private final PmStore s;
    private final Procedures procedures;
    private final MaintenanceAssetApi assets;
    private final MaintenanceOrderApi orders;
    private final ScheduleApi schedule;
    private final MaintenanceInspectionApi inspection;

    public OrderGeneration(
            PmStore s,
            Procedures procedures,
            MaintenanceAssetApi assets,
            MaintenanceOrderApi orders,
            ScheduleApi schedule,
            MaintenanceInspectionApi inspection) {
        this.s = s;
        this.procedures = procedures;
        this.assets = assets;
        this.orders = orders;
        this.schedule = schedule;
        this.inspection = inspection;
    }

    public Work estimate(Work w, Procedure p) {
        if (p == null) return w;
        var parts = new ArrayList<>(w.parts());
        parts.addAll(p.work().parts());
        var permits = new LinkedHashSet<>(w.permits());
        permits.addAll(p.work().permits());
        return new Work(
                w.title(),
                w.level(),
                w.stop(),
                p.work().hours(),
                w.cost(),
                List.copyOf(permits),
                parts);
    }

    public EquipmentRef machine(Row row, UUID actor) {
        if (!s.active(actor) || !s.allows(actor, row.kind(), row.id(), row.owner(), true))
            throw absent();
        var e = assets.locked(actor, row.equipment()).orElseThrow(PmStore::absent);
        expect(of(e).equals(row.owner()) && runnable(e.useStatus()) && !e.usageBlocked());
        return e;
    }

    Task task(UUID source, Work w, Row proc) {
        var p = proc == null ? null : s.body(proc, Procedure.class);
        var estimate = estimate(w, p);
        List<Operation> actions =
                p == null
                        ? List.of()
                        : p.steps().stream()
                                .map(
                                        v ->
                                                new Operation(
                                                        UUID.randomUUID(),
                                                        v.section(),
                                                        v.text(),
                                                        v.standard(),
                                                        v.measured(),
                                                        v.lower(),
                                                        v.upper(),
                                                        v.control(),
                                                        v.acceptance()))
                                .toList();
        return new Task(
                source,
                proc == null ? null : proc.id(),
                estimate.title(),
                estimate.hours(),
                estimate.cost(),
                estimate.permits(),
                frozen(actions),
                estimate.parts().stream()
                        .map(v -> new Requirement(v.code(), v.name(), v.unit(), v.quantity()))
                        .toList());
    }

    public UUID issue(List<Row> rows, UUID actor) {
        var first = rows.getFirst();
        var e = machine(first, actor);
        var tasks = new ArrayList<Task>();
        UUID executor = null;
        var ids = new HashSet<UUID>();
        for (var row : rows) {
            expect(ids.add(row.id()) && row.owner().equals(first.owner()) && row.order() == null);
            Work work;
            switch (row.kind()) {
                case "ITEM" -> {
                    var plan = s.raw("PLAN", row.parent(), true);
                    expect(
                            row.is("PENDING")
                                    && plan.is("RELEASED")
                                    && s.allows(actor, "PLAN", plan.id(), plan.owner(), true));
                    var item = s.body(row, ScheduleLine.class).item();
                    executor = item.executor();
                    work = item.work();
                    expect(s.has(actor, "plan:compile"));
                }
                case "BACKLOG" -> {
                    expect(row.is("PENDING") && s.has(actor, "backlog:edit"));
                    work = s.body(row, Backlog.class).work();
                }
                case "DUE" -> {
                    expect(
                            row.is("READY")
                                    && s.has(actor, "due:generate")
                                    && s.allows(actor, "DUE", row.id(), row.owner(), true));
                    var due = s.body(row, Due.class);
                    expect(
                            due.request() == null
                                    && due.work() != null
                                    && due.work().stop() == null);
                    var parent = s.raw("APPLICATION", row.parent(), true);
                    expect(
                            parent.is("ACTIVE")
                                    && s.body(parent, Application.class)
                                            .standard()
                                            .classification()
                                            .equals(e.classId()));
                    if (due.anomaly() != null)
                        expect(!inspection.repairRequested(due.anomaly(), e.id()));
                    work = due.work();
                }
                default -> throw bad();
            }
            var proc = procedures.forOrder(actor, e.classId(), work.level()).orElse(null);
            tasks.add(task(row.id(), work, proc));
        }
        boolean plan = !"DUE".equals(first.kind());
        var order =
                orders.createAndSubmit(
                                new Order(
                                        UUID.randomUUID(),
                                        actor,
                                        e.id(),
                                        plan ? "PLANNED" : "PM",
                                        frozen(tasks),
                                        executor,
                                        first.start(),
                                        first.end()))
                        .id();
        for (int n = 0; n < rows.size(); n++) {
            var row = rows.get(n);
            if ("DUE".equals(row.kind())) link(row, order, tasks.get(n).procedure(), actor);
            else {
                s.move(row, "GENERATED", order, row.target(), actor, "generate");
                var backlog = row;
                if ("ITEM".equals(row.kind())) {
                    var item = s.body(row, ScheduleLine.class).item();
                    var b = item.backlog();
                    var assigned = row.id();
                    if (item.annual() != null) {
                        var annual = s.raw("ITEM", item.annual(), true);
                        expect(
                                annual.is("SPLIT")
                                        && row.id().equals(annual.target())
                                        && annual.order() == null
                                        && annual.owner().equals(row.owner())
                                        && s.allows(
                                                actor, "ITEM", annual.id(), annual.owner(), true));
                        s.move(annual, "SPLIT", order, row.id(), actor, "monthly-order");
                        var inherited = s.body(annual, ScheduleLine.class).item().backlog();
                        if (inherited != null) {
                            expect(b == null);
                            assigned = annual.id();
                            b = inherited;
                        }
                    }
                    if (b == null) continue;
                    backlog = s.raw("BACKLOG", b, true);
                    expect(
                            backlog.is("PLANNED")
                                    && assigned.equals(backlog.target())
                                    && row.owner().equals(backlog.owner())
                                    && s.allows(
                                            actor, "BACKLOG", backlog.id(), backlog.owner(), true));
                    s.move(backlog, "GENERATED", order, assigned, actor, "generate");
                }
                if (backlog.key().startsWith("DUE/")) {
                    var due = s.raw("DUE", backlog.parent(), true);
                    expect(
                            due.is("BACKLOG")
                                    && backlog.id().equals(due.target())
                                    && due.owner().equals(backlog.owner())
                                    && s.allows(actor, "DUE", due.id(), due.owner(), true));
                    var origin = s.body(due, Due.class);
                    expect(s.raw("APPLICATION", due.parent(), true).is("ACTIVE"));
                    if (origin.anomaly() != null)
                        expect(!inspection.repairRequested(origin.anomaly(), e.id()));
                    link(due, order, tasks.get(n).procedure(), actor);
                }
            }
        }
        return order;
    }

    private void link(Row row, UUID wo, UUID proc, UUID actor) {
        var d = s.body(row, Due.class);
        expect(d.request() == null);
        if (d.scheduleId() != null) schedule.markGenerated(d.scheduleId(), "WO", wo);
        s.save(
                row,
                "GENERATED",
                new Due(
                        d.scheduleId(),
                        d.anomaly(),
                        d.rule(),
                        d.type(),
                        d.point(),
                        d.work(),
                        d.post(),
                        d.statutory(),
                        d.deferrals(),
                        d.backlog(),
                        proc,
                        null),
                row.start(),
                null,
                wo,
                row.target(),
                actor,
                "generate");
    }

    public void generate(UUID equipment) {
        s.mutex("due/" + equipment);
        var candidates = new LinkedHashMap<UUID, Row>();
        var jobs = new ArrayList<Job>();
        for (var r : s.rows("DUE", null)) {
            if (!equipment.equals(r.equipment()) || !r.is("READY")) continue;
            var v = s.raw("DUE", r.id(), true);
            var d = s.body(v, Due.class);
            if (!v.is("READY")
                    || d.work() == null
                    || d.request() != null
                    || !s.raw("APPLICATION", v.parent(), false).is("ACTIVE")) continue;
            if (d.anomaly() != null && inspection.repairRequested(d.anomaly(), equipment)) {
                s.state(v, "REVIEW", null);
                continue;
            }
            candidates.put(v.id(), v);
            jobs.add(
                    new Job(
                            v.id(),
                            equipment,
                            d.point(),
                            v.start() == null ? s.today() : v.start(),
                            d.work().stop(),
                            d.anomaly() != null,
                            d.statutory(),
                            v.author() + "/" + Objects.toString(d.post(), "")));
        }
        for (var group : groups(jobs, s.parameter("merge-window-days"))) {
            var rows = group.stream().map(v -> candidates.get(v.id())).toList();
            issue(rows, rows.getFirst().author());
        }
    }
}

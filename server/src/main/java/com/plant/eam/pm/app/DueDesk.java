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
import com.plant.eam.inspection.api.AnomalyModel.AnomalyRaised;
import com.plant.eam.inspection.api.MaintenanceInspectionApi;
import com.plant.eam.maint.api.*;
import com.plant.eam.maint.api.MaintenanceOrderApi.Progress;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.schedule.api.*;
import com.plant.eam.schedule.spi.RuntimeProvider;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class DueDesk {
    private final PmStore s;
    private final JdbcTemplate db;
    private final ShutdownBacklog backlog;
    private final MaintenanceInspectionApi inspection;
    private final ScheduleApi schedule;
    private final GeneratedDueApi generated;
    private final RuntimeProvider runtime;
    private final MaintenanceOrderApi orders;
    private final ApplicationEventPublisher events;
    private final ObjectProvider<OrderGeneration> generation;
    private final UserQueryApi users;
    private final OrgQueryApi org;

    public DueDesk(
            PmStore s,
            JdbcTemplate db,
            ShutdownBacklog backlog,
            MaintenanceInspectionApi inspection,
            ScheduleApi schedule,
            GeneratedDueApi generated,
            RuntimeProvider runtime,
            MaintenanceOrderApi orders,
            ApplicationEventPublisher events,
            ObjectProvider<OrderGeneration> generation,
            UserQueryApi users,
            OrgQueryApi org) {
        this.s = s;
        this.db = db;
        this.backlog = backlog;
        this.inspection = inspection;
        this.schedule = schedule;
        this.generated = generated;
        this.runtime = runtime;
        this.orders = orders;
        this.events = events;
        this.generation = generation;
        this.users = users;
        this.org = org;
    }

    public record Generate(UUID equipment) implements com.plant.eam.common.api.DomainEvent {}

    @org.springframework.modulith.events.ApplicationModuleListener
    public void run(Generate event) {
        generation.getObject().generate(event.equipment());
    }

    public void onDue(List<DueItem> items) {
        var equipment = new HashSet<UUID>();
        for (var item : items) {
            var key = "schedule/" + item.id();
            s.mutex(key);
            if (s.find("DUE", key).isPresent()) continue;
            if (!"PM_ITEM".equals(item.ownerType())) {
                oil(item, key);
                continue;
            }
            var row = s.raw("APPLICATION", item.ownerId(), true);
            var app = s.body(row, Application.class);
            expect(item.objectId().equals(row.equipment()) && item.ruleId().equals(app.rule()));
            create(row, app, key, item, null, false);
            equipment.add(row.equipment());
        }
        equipment.forEach(id -> events.publishEvent(new Generate(id)));
    }

    @org.springframework.modulith.events.ApplicationModuleListener
    public void anomaly(AnomalyRaised event) {
        if (event.equipmentId() == null || event.checkItemId() == null) return;
        boolean overlap = inspection.overlap(event);
        for (var row : s.rows("APPLICATION", null)) {
            if (!event.equipmentId().equals(row.equipment()) || !row.is("ACTIVE")) continue;
            var app = s.body(row, Application.class);
            var spec = app.standard();
            if (!event.checkItemId().equals(spec.checkItem())
                    || !event.level().name().equals(spec.severity())) continue;
            var key = "condition/" + event.anomalyId() + "/" + row.id();
            s.mutex(key);
            if (s.find("DUE", key).isPresent()) continue;
            create(row, app, key, null, event, overlap);
            if (!overlap) events.publishEvent(new Generate(row.equipment()));
        }
    }

    private void create(
            Row row,
            Application app,
            String key,
            DueItem item,
            AnomalyRaised anomaly,
            boolean overlap) {
        var spec = app.standard();
        var state = anomaly != null;
        var status = destination(state, overlap, spec.work().stop());
        var due =
                new Due(
                        state ? null : item.id(),
                        state ? anomaly.anomalyId() : null,
                        state ? null : item.ruleId(),
                        state ? "CONDITION" : "PM_ITEM",
                        app.point(),
                        spec.work(),
                        spec.post(),
                        spec.statutory(),
                        0,
                        null,
                        null,
                        null);
        var r =
                s.add(
                        "DUE",
                        row.owner(),
                        row.id(),
                        key,
                        row.title(),
                        status,
                        due,
                        state
                                ? anomaly.foundAt().atZoneSameInstant(ZONE).toLocalDate()
                                : item.dueDate(),
                        null,
                        state ? null : item.dueRuntime(),
                        row.author());
        if (r.is("BACKLOG")) {
            var b =
                    backlog.insert(
                            "DUE",
                            r.id(),
                            new Backlog(row.equipment(), spec.work(), "PM"),
                            row.owner(),
                            row.author());
            r =
                    s.save(
                            r,
                            "BACKLOG",
                            new Due(
                                    due.scheduleId(),
                                    due.anomaly(),
                                    due.rule(),
                                    due.type(),
                                    due.point(),
                                    due.work(),
                                    due.post(),
                                    due.statutory(),
                                    0,
                                    b.id(),
                                    null,
                                    null),
                            r.start(),
                            null,
                            null,
                            b.id(),
                            null,
                            "backlog");
        }
        alert(r, false);
    }

    private void oil(DueItem item, String key) {
        var row = s.raw("POINT", item.ownerId(), true);
        var point = s.body(row, LubeSpecification.class);
        boolean change = oilType(true).equals(item.ownerType());
        expect(
                item.ruleId().equals(change ? point.change() : point.refill())
                        && row.equipment().equals(item.objectId()));
        var data =
                new Due(
                        item.id(),
                        null,
                        item.ruleId(),
                        item.ownerType(),
                        point.standard().point(),
                        null,
                        point.standard().post(),
                        false,
                        0,
                        null,
                        null,
                        null);
        var task =
                s.add(
                        "DUE",
                        row.owner(),
                        row.id(),
                        key,
                        row.title() + (change ? " · 换油" : " · 补油"),
                        "OPEN",
                        data,
                        item.dueDate(),
                        null,
                        null,
                        row.author());
        schedule.markGenerated(item.id(), "LUBE_TASK", task.id());
        alert(task, false);
    }

    public void alert(Row row, boolean overdue) {
        var d = s.body(row, Due.class);
        boolean oil = d.work() == null;
        String topic = (oil ? "lube." : "due.") + (overdue ? "overdue" : "due");
        String title = (oil ? "润滑" : "维护") + (overdue ? "逾期" : "到期提醒");
        if (d.post() == null && !oil) {
            s.notice(row, "due:view", topic, title, row.author());
            return;
        }
        var unit =
                oil
                        ? s.body(s.raw("POINT", row.parent(), false), LubeSpecification.class)
                                .standard()
                                .org()
                        : null;
        for (var u : users.activeUsers())
            if (u.personId() != null
                    && (d.post() != null && org.currentPostIds(u.personId()).contains(d.post())
                            || unit != null
                                    && org.currentPostOrgUnitIds(u.personId()).contains(unit)))
                s.notice(row, oil ? "lube:execute" : "due:view", topic, title, u.id());
    }

    @org.springframework.modulith.events.ApplicationModuleListener
    public void progress(Progress event) {
        if (!orders.proven(event)) return;
        for (var v : s.byOrder(event.id())) {
            if (v.is("DONE") || !event.equipment().equals(v.equipment())) continue;
            if (completes(v.order(), event.id(), event.status())) {
                if ("DUE".equals(v.kind())) {
                    var due = s.body(v, Due.class);
                    if (due.scheduleId() != null) {
                        var completed = orders.completion(event).orElseThrow(PmStore::conflict);
                        var meter =
                                v.hours() == null
                                        ? null
                                        : runtime.cumulativeHours(v.equipment(), completed);
                        expect(v.hours() == null || meter != null);
                        schedule.markDone(
                                due.scheduleId(),
                                completed.atZoneSameInstant(ZONE).toOffsetDateTime(),
                                meter);
                        advance(v, due);
                    }
                }
                s.save(
                        v,
                        "DONE",
                        null,
                        v.start(),
                        v.end(),
                        event.id(),
                        v.target(),
                        null,
                        "close/" + event.at().atZoneSameInstant(ZONE).toLocalDate());
            } else if (Set.of("CANCELLED", "REJECTED", "VOIDED").contains(event.status())) {
                String next = v.is("SPLIT") ? "SPLIT" : "PENDING";
                if ("DUE".equals(v.kind())) {
                    var due = s.body(v, Due.class);
                    if (due.scheduleId() != null)
                        generated.reopen(due.scheduleId(), "WO", event.id());
                    next = due.backlog() == null ? "READY" : "BACKLOG";
                } else if ("BACKLOG".equals(v.kind()) && v.target() != null) next = "PLANNED";
                s.move(v, next, null, v.target(), null, event.status());
            } else if ("ITEM".equals(v.kind()) && !v.is("SPLIT") && !v.is(event.status()))
                s.state(v, event.status(), null);
        }
    }

    public void advance(Row v, Due due) {
        var app = s.raw("APPLICATION", v.parent(), true);
        var updated = generated.rule(due.rule());
        s.save(app, app.status(), null, updated.nextDueDate(), null, null, null, null, "advance");
    }

    public void resume(UUID id) {
        var row = s.raw("DUE", id, true);
        if (!row.is("DEFERRED")
                || row.start().minusDays(s.parameter("generate-ahead-days")).isAfter(s.today()))
            return;
        var due = s.body(row, Due.class);
        if (due.work() == null) {
            schedule.markGenerated(due.scheduleId(), "LUBE_TASK", id);
            alert(s.state(row, "OPEN", null), false);
        } else if (due.backlog() != null) {
            var b = s.raw("BACKLOG", due.backlog(), true);
            expect(b.is("DEFERRED"));
            s.state(b, "PENDING", null);
            s.state(row, "BACKLOG", null);
        } else s.state(row, "READY", null);
    }
}

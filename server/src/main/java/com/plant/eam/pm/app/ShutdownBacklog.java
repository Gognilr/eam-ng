package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;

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
import com.plant.eam.pm.api.HazardBacklogApi;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.schedule.api.*;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class ShutdownBacklog
        implements com.plant.eam.pm.api.ProjectBacklogApi,
                com.plant.eam.pm.api.ComplianceBacklogApi,
                HazardBacklogApi,
                com.plant.eam.pm.api.BacklogApi,
                com.plant.eam.maint.spi.ShutdownPool {
    private final PmStore s;
    private final AssetReferenceLockApi assets;
    private final NumberingApi numbers;
    private final DataScopeChecker scope;
    private final PermissionApi rights;

    public ShutdownBacklog(
            PmStore s,
            AssetReferenceLockApi assets,
            NumberingApi numbers,
            DataScopeChecker scope,
            PermissionApi rights) {
        this.s = s;
        this.assets = assets;
        this.numbers = numbers;
        this.scope = scope;
        this.rights = rights;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.context.ApplicationEventPublisher events;

    @Override
    public UUID fromHazard(UUID hazard, int version, Backlog command) {
        var actor = s.require("backlog:edit");
        scope.requireWrite("HAZARD", hazard);
        check(version >= 0 && command.work().stop() != null);
        var owner = of(assets.lockEquipment(command.equipment()));
        var key = "HAZARD/" + hazard + "/" + version;
        s.mutex(key);
        var prior = s.find("BACKLOG", key);
        if (prior.isPresent()) {
            var row = prior.get();
            expect(
                    row.is("PENDING")
                            && s.visible(row, true)
                            && s.body(row, Backlog.class).equals(command));
            s.guard(row, true);
            return row.id();
        }
        var item =
                s.add(
                        "BACKLOG",
                        owner,
                        hazard,
                        key,
                        numbers.next("PM_BACKLOG", Map.of()) + " · " + command.work().title(),
                        "PENDING",
                        command,
                        null,
                        null,
                        null,
                        actor);
        s.notice(item, "backlog:view", "backlog.added", "新增停机待办", actor);
        s.guard(item, true);
        return item.id();
    }

    @Override
    public boolean proven(Cancelled event) {
        var e = s.raw("BACKLOG", event.item(), true);
        return e.is("CANCELLED")
                && e.version() == event.version()
                && event.hazard().equals(e.parent())
                && e.key().startsWith("HAZARD/" + event.hazard() + "/");
    }

    @Override
    public UUID due(
            UUID task,
            UUID org,
            String specialty,
            String domain,
            UUID unit,
            UUID creator,
            Backlog work) {
        var owner = new Owner(org, specialty, domain, work.equipment(), unit);
        if (!s.active(creator)
                || !s.has(creator, "backlog:edit")
                || !s.allows(creator, "BACKLOG", null, owner, true)) throw denied();
        return insert("SPECIALTY", task, work, owner, creator).id();
    }

    @Override
    public UUID add(String source, UUID origin, Backlog command) {
        var user = s.require("backlog:edit");
        check(
                Set.of("MANUAL", "HAZARD", "INSPECTION", "SPECIALTY", "LDAR").contains(source)
                        && origin != null);
        if (!"MANUAL".equals(source))
            scope.requireRead(
                    switch (source) {
                        case "HAZARD" -> "HAZARD";
                        case "INSPECTION" -> "INSP_ANOMALY";
                        case "LDAR" -> "LDAR_READING";
                        default -> "COMPLIANCE";
                    },
                    origin);
        var row =
                insert(
                        source,
                        origin,
                        command,
                        of(assets.lockEquipment(command.equipment())),
                        user);
        s.guard(row, true);
        return row.id();
    }

    @Override
    public UUID transfer(
            UUID order,
            UUID equipment,
            String content,
            String priority,
            String shutdown,
            BigDecimal hours,
            BigDecimal cost) {
        var user = s.actor();
        if (!rights.has(user, "maint:wo:evaluate")) throw denied();
        scope.requireWrite("WO", order);
        check("UNIT".equals(shutdown) || "SWITCH".equals(shutdown));
        var work = new Work(content, "ITEM", shutdown, hours, cost, List.of(), List.of());
        var row =
                insert(
                        "WO",
                        order,
                        new Backlog(equipment, work, priority),
                        of(assets.lockEquipment(equipment)),
                        user);
        s.guard(row, true);
        return row.id();
    }

    public Row insert(String source, UUID origin, Backlog cmd, Owner owner, UUID actor) {
        var key = source + "/" + origin;
        s.mutex(key);
        var prior = s.find("BACKLOG", key);
        if (prior.isPresent()) {
            expect(s.body(prior.get(), Backlog.class).equals(cmd));
            return prior.get();
        }
        check(cmd.work().stop() != null);
        var row =
                s.add(
                        "BACKLOG",
                        owner,
                        origin,
                        key,
                        numbers.next("PM_BACKLOG", Map.of()) + " · " + cmd.work().title(),
                        "PENDING",
                        cmd,
                        null,
                        null,
                        null,
                        actor);
        s.notice(row, "backlog:view", "backlog.added", "新增停机待办", actor);
        return row;
    }

    public List<PmView> openItems(UUID unit) {
        s.require("backlog:view");
        return s.rows("BACKLOG", null).stream()
                .filter(e -> e.is("PENDING") && (unit == null || unit.equals(e.owner().unit())))
                .filter(e -> s.visible(e, false))
                .map(e -> s.view(e, List.of()))
                .toList();
    }

    public void markPlanned(List<UUID> ids, UUID project) {
        var actor = s.require("backlog:edit");
        scope.requireWrite("PROJECT", project);
        for (var id : ids.stream().distinct().sorted().toList()) {
            var e = s.get("BACKLOG", id, true);
            expect(e.is("PENDING"));
            s.move(e, "PLANNED", null, project, actor, "project");
        }
    }

    public void cancel(UUID id, int version, String reason) {
        var actor = s.require("backlog:edit");
        var e = s.get("BACKLOG", id, true);
        check(reason != null && !reason.isBlank());
        expect(e.version() == version && e.is("PENDING") && !e.key().startsWith("DUE/"));
        var cancelled = s.move(e, "CANCELLED", null, null, actor, reason);
        if (e.parent() != null && e.key().startsWith("HAZARD/" + e.parent() + "/"))
            events.publishEvent(new Cancelled(e.parent(), e.id(), cancelled.version()));
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<com.plant.eam.lifecycle.spi.ProjectTransfer> projects;

    public Pending pending(UUID id, int version) {
        s.require("backlog:view");
        s.require("backlog:edit");
        var e = s.get("BACKLOG", id, true);
        expect(e.is("PENDING") && e.version() == version);
        var item = s.body(e, Backlog.class);
        return new Pending(id, version, item.equipment(), item.work().title(), item.work().cost());
    }

    @org.springframework.context.event.EventListener
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void executed(com.plant.eam.lifecycle.spi.ProjectTransfer.Fulfilled event) {
        if (!"PM_BACKLOG".equals(event.type())) return;
        if (!projects.getObject().proven(event)) throw conflict();
        var e = s.raw("BACKLOG", event.source(), true);
        expect(
                event.project().equals(e.target())
                        && event.equipment().equals(e.owner().equipment()));
        if (e.is("DONE") && event.order().equals(e.order())) return;
        expect(e.is("PLANNED") && e.version() == event.sourceVersion() + 1 && e.order() == null);
        var result =
                s.move(e, "DONE", event.order(), event.project(), s.actor(), "project-executed");
        expect(result.version() == e.version() + 1);
    }

    public boolean completed(UUID id, UUID project, UUID order) {
        var row = s.raw("BACKLOG", id, true);
        return row.is("DONE") && project.equals(row.target()) && order.equals(row.order());
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<OrderGeneration> generator;

    @org.springframework.beans.factory.annotation.Autowired private ObjectProvider<Demand> demand;

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<Procedures> procedure;

    public void release(UUID id, int version, UUID project) {
        var actor = s.require("backlog:edit");
        scope.requireWrite("PROJECT", project);
        var row = s.get("BACKLOG", id, true);
        expect(
                row.is("PLANNED")
                        && row.version() == version + 1
                        && project.equals(row.target())
                        && row.order() == null);
        s.move(row, "PENDING", null, null, actor, "project-release");
    }

    public BigDecimal capacity(UUID executor) {
        if (!s.has(s.actor(), "plan:view")) return null;
        return s.find("CAPACITY", executor.toString())
                .filter(v -> s.visible(v, false))
                .map(v -> s.body(v, Capacity.class).dailyHours())
                .orElse(null);
    }

    public MaintenanceOrderApi.Task procedure(
            UUID project, UUID backlog, UUID equipment, UUID source, String level) {
        scope.requireWrite("PROJECT", project);
        scope.requireRead("EQUIPMENT", equipment);
        var machine = assets.lockEquipment(equipment);
        Work work = null;
        if (backlog != null) {
            s.require("backlog:view");
            var row = s.get("BACKLOG", backlog, false);
            expect(
                    row.is("PLANNED")
                            && project.equals(row.target())
                            && equipment.equals(row.equipment()));
            work = s.body(row, Backlog.class).work();
            level = work.level();
        }
        var doc =
                procedure
                        .getObject()
                        .forOrder(s.actor(), machine.classId(), level)
                        .orElseThrow(PmStore::conflict);
        return generator
                .getObject()
                .task(source, work == null ? s.body(doc, Procedure.class).work() : work, doc);
    }

    public byte[] demand(UUID project, List<UUID> ids) throws java.io.IOException {
        scope.requireRead("PROJECT", project);
        return demand.getObject().projectSheet(project, ids);
    }
}

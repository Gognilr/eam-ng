package com.plant.eam.project.app;

import static com.plant.eam.project.app.ProjectStore.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.maint.api.ProjectExecutionApi;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.*;
import com.plant.eam.project.api.*;
import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.project.api.Turnaround.*;
import com.plant.eam.project.domain.Overhaul;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ScopePlanning {
    private static final int TITLE_LENGTH = 500;
    private static final int COMPLETE_PERCENT = 100;

    private final ProjectStore s;
    private final ProjectSources sources;
    private final ProjectOriginalApi originals;
    private final ProjectReadiness site;
    private final ProjectExecutionApi work;
    private final BacklogApi backlog;
    private final ProjectBacklogApi pm;
    private final ProfessionalEvidenceApi specialty;
    private final AssetReferenceLockApi assets;
    private final DataScopeChecker scope;
    private final OrgQueryApi org;
    private final UserQueryApi users;
    private final TurnaroundRecords records;
    private final RuleEngine rules;
    private final Ids ids;
    private final JdbcTemplate db;

    public ScopePlanning(
            ProjectStore s,
            ProjectSources sources,
            ProjectOriginalApi originals,
            ProjectReadiness site,
            ProjectExecutionApi work,
            BacklogApi backlog,
            ProjectBacklogApi pm,
            ProfessionalEvidenceApi specialty,
            AssetReferenceLockApi assets,
            DataScopeChecker scope,
            OrgQueryApi org,
            UserQueryApi users,
            TurnaroundRecords records,
            RuleEngine rules,
            Ids ids,
            JdbcTemplate db) {
        this.s = s;
        this.sources = sources;
        this.originals = originals;
        this.site = site;
        this.work = work;
        this.backlog = backlog;
        this.pm = pm;
        this.specialty = specialty;
        this.assets = assets;
        this.scope = scope;
        this.org = org;
        this.users = users;
        this.records = records;
        this.rules = rules;
        this.ids = ids;
        this.db = db;
    }

    private ScopeLine line(Dossier d, UUID id) {
        return d.pool.stream()
                .filter(l -> l.id.equals(id))
                .findFirst()
                .orElseThrow(ProjectStore::hidden);
    }

    private void submit(ProjectFile f, Dossier d, Input c, UUID source, Integer version) {
        var l = new ScopeLine();
        l.id = ids.newId();
        l.source = source;
        l.sourceVersion = version;
        l.equipment = c.equipment;
        l.title = c.title;
        l.cost = c.cost;
        l.kind = text(c.kind);
        l.status = "SUBMITTED";
        if (!Set.of("MANUAL", "WORKSHOP").contains(l.kind)) {
            check(source != null && version != null);
            expect(
                    d.pool.stream()
                            .noneMatch(
                                    x ->
                                            source.equals(x.source)
                                                    && !Set.of("REMOVED", "REJECTED")
                                                            .contains(x.status)));
        }
        switch (l.kind) {
            case "BACKLOG" -> {
                var original = pm.pending(source, version);
                expect(source.equals(original.id()) && original.version() == version);
                l.equipment = original.equipment();
                l.title = original.title();
                l.cost = original.cost();
                backlog.markPlanned(List.of(source), f.id);
            }
            case "INSPECTION" -> {
                var task = specialty.inspection(source);
                expect(
                        task.version() == version
                                && "PLANNED".equals(task.status())
                                && task.backlog() == null
                                && !task.due().isAfter(f.end)
                                && task.order() == null);
                l.equipment = task.equipment();
                l.title = task.name() + " · " + task.definition().basis();
            }
            case "REFORM" -> {
                check(!f.id.equals(source));
                var ref = originals.original(source, version).file();
                expect(
                        "TECH_REFORM".equals(ref.type)
                                && Set.of("DESIGN", "TENDER", "PREPARE", "EXECUTE")
                                        .contains(ref.status));
                l.equipment = ref.equipment;
                l.title = ref.title;
                l.cost = ref.estimate;
            }
            case "MANUAL", "WORKSHOP" -> check(source == null && version == null);
            default -> throw denied();
        }
        check(
                l.equipment != null
                        && text(l.title).length() <= TITLE_LENGTH
                        && l.cost != null
                        && l.cost.signum() >= 0);
        scope.requireWrite("EQUIPMENT", l.equipment);
        var e = assets.lockEquipment(l.equipment);
        l.location = e.locationId();
        l.specialty = e.specialtyCode();
        expect(
                l.location != null
                        && f.owner.equals(e.ownerOrgId())
                        && (f.domain == null || f.domain.equals(e.domainCode()))
                        && (f.specialty == null || f.specialty.equals(l.specialty)));
        scope.requireRead("ASSET_LOCATION", l.location);
        d.pool.add(l);
    }

    private void include(ProjectFile f, ScopeLine l) {
        var e = assets.lockEquipment(l.equipment);
        scope.requireWrite("EQUIPMENT", e.id());
        expect(
                l.location.equals(e.locationId())
                        && f.owner.equals(e.ownerOrgId())
                        && Objects.equals(l.specialty, e.specialtyCode()));
        if ("REFORM".equals(l.kind)) originals.original(l.source, l.sourceVersion);
        if ("INSPECTION".equals(l.kind))
            expect(specialty.inspection(l.source).version() == l.sourceVersion);
        boolean pooled = "BACKLOG".equals(l.kind);
        l.item = ids.newId();
        l.status = "INCLUDED";
        var x =
                new Subitem(
                        l.item,
                        l.title,
                        l.equipment,
                        l.location,
                        pooled ? l.source : null,
                        pooled ? l.sourceVersion : null,
                        null,
                        0,
                        null,
                        null);
        sources.add(f, x, s.actor().id());
        f.items.add(x);
    }

    private void remove(ProjectFile f, ScopeLine l) {
        if (l.item != null) {
            var x = ProjectSources.find(f, l.item);
            expect(x.order() == null);
            expect(
                    db.update(
                                    "update project.assignment set released_at=? where project_id=? and subitem_id=? and order_id is null and released_at is null",
                                    s.now(),
                                    f.id,
                                    x.id())
                            == 1);
            f.items.remove(x);
        }
        if ("BACKLOG".equals(l.kind)) pm.release(l.source, l.sourceVersion, f.id);
        l.status = l.item == null ? "REJECTED" : "REMOVED";
    }

    private static boolean submitted(ScopeLine v) {
        return "SUBMITTED".equals(v.status);
    }

    public void act(ProjectFile f, Dossier d, String action, Input c) {
        switch (action) {
            case "commander" -> {
                check(c.person != null && users.user(c.person).filter(UserRef::active).isPresent());
                expect(!d.frozen);
                d.commander = c.person;
            }
            case "propose" -> {
                if (c.selection == null) submit(f, d, c, c.source, c.sourceVersion);
                else {
                    check(
                            "BACKLOG".equals(c.kind)
                                    && !c.selection.isEmpty()
                                    && c.selection.stream()
                                            .allMatch(v -> v != null && v.id() != null));
                    for (var selected :
                            c.selection.stream()
                                    .sorted(Comparator.comparing(Selection::id))
                                    .toList()) submit(f, d, c, selected.id(), selected.version());
                }
            }
            case "assess" -> {
                var l = line(d, c.target);
                expect(submitted(l));
                if (!org.specialtyCodes(s.actor().personId()).contains(l.specialty)) throw denied();
                l.reviewer = s.actor().id();
                l.opinion = text(c.note);
                if ("PASS".equals(c.kind)) l.status = "REVIEWED";
                else {
                    check("REJECT".equals(c.kind));
                    remove(f, l);
                }
            }
            case "freeze" -> {
                expect(
                        !d.frozen
                                && d.commander != null
                                && d.pool.stream().noneMatch(ScopePlanning::submitted));
                d.scopePin =
                        rules.pin(List.of("PRJ_SCOPE_CHANGE_FLOW")).get("PRJ_SCOPE_CHANGE_FLOW");
                expect(d.scopePin != null);
                for (var l : d.pool) if ("REVIEWED".equals(l.status)) include(f, l);
                d.baseline = f.items.size();
                expect(d.baseline > 0);
                d.frozen = true;
            }
            case "scope" -> {
                var l = line(d, c.target);
                expect(d.frozen && d.commander != null);
                if ("REMOVE".equals(c.kind))
                    expect(
                            "INCLUDED".equals(l.status)
                                    && ProjectSources.find(f, l.item).order() == null);
                else expect("ADD".equals(c.kind) && "REVIEWED".equals(l.status));
                expect(d.pool.stream().noneMatch(v -> "APPROVED".equals(v.status)));
                var reason = text(c.reason);
                records.start(
                        f,
                        d,
                        "SCOPE",
                        ("ADD".equals(c.kind) ? "追加" : "删减") + " · " + l.title,
                        Map.of(
                                "scope.changeKind",
                                c.kind,
                                "scope.estCost",
                                l.cost,
                                "commanderId",
                                d.commander.toString()));
                l.status = "PENDING_APPROVAL";
                d.decisions.add(
                        new ScopeDecision(l.id, c.kind, d.approval, reason, l.status, s.now()));
            }
            case "apply-scope" -> {
                var last = d.decisions.getLast();
                var l = line(d, last.line());
                expect("APPROVED".equals(l.status) && "APPROVED".equals(last.outcome()));
                if ("ADD".equals(last.action())) include(f, l);
                else {
                    remove(f, l);
                    d.requirements.remove(l.item);
                    d.evidence.remove(l.item);
                }
                d.applied++;
                d.decisions.set(
                        d.decisions.size() - 1,
                        new ScopeDecision(
                                l.id,
                                last.action(),
                                last.approval(),
                                last.reason(),
                                "APPLIED",
                                s.now()));
            }
            case "generate" -> {
                var l = line(d, c.target);
                expect(
                        Overhaul.generatable(d.frozen, l.status)
                                && ProjectSources.find(f, l.item).order() == null);
                if ("INSPECTION".equals(l.kind))
                    expect(specialty.inspection(l.source).version() == l.sourceVersion);
                if ("REFORM".equals(l.kind)) originals.original(l.source, l.sourceVersion);
                var task =
                        pm.procedure(
                                f.id,
                                "BACKLOG".equals(l.kind) ? l.source : null,
                                l.equipment,
                                l.id,
                                c.code);
                sources.order(f, l.item);
                var x = ProjectSources.find(f, l.item);
                work.bindSteps(f.id, l.item, x.order(), task);
            }
            case "network" -> {
                check(
                        c.tasks != null
                                && c.edges != null
                                && !c.tasks.isEmpty()
                                && c.tasks.size() == f.items.size());
                for (var t : c.tasks) {
                    check(
                            t != null
                                    && t.order() != null
                                    && t.executor() != null
                                    && t.hours() != null
                                    && t.hours().signum() > 0);
                    text(t.group());
                    expect(t.order().equals(ProjectSources.find(f, t.item()).order()));
                    expect("ACTIVE".equals(org.unit(t.executor()).status()));
                }
                try {
                    Overhaul.plan(c.tasks, c.edges);
                } catch (IllegalArgumentException | ArithmeticException ex) {
                    throw conflict();
                }
                d.tasks = List.copyOf(c.tasks);
                d.edges = List.copyOf(c.edges);
                expect(
                        conflicts(f, d, network(f, d, s.today())).stream()
                                .noneMatch(v -> v.startsWith("主备")));
            }
            case "daily" -> {
                var x = ProjectSources.find(f, c.item);
                var task =
                        d.tasks.stream()
                                .filter(t -> t.item().equals(x.id()))
                                .findFirst()
                                .orElseThrow(ProjectStore::hidden);
                var actor = s.actor();
                if (!actor.id().equals(f.manager) && !actor.orgUnitId().equals(task.executor()))
                    throw denied();
                check(
                        c.observed != null
                                && !c.observed.isAfter(s.now())
                                && c.order != null
                                && c.sourceVersion != null
                                && c.percent != null);
                var day = c.observed.atZoneSameInstant(s.now().getOffset()).toLocalDate();
                expect(
                        x.completion() == null
                                && x.order().equals(c.order)
                                && c.order.equals(task.order())
                                && c.percent >= 0
                                && c.percent < COMPLETE_PERCENT
                                && d.daily.stream()
                                        .noneMatch(
                                                r ->
                                                        x.id().equals(r.item())
                                                                && r.day().isAfter(day)));
                work.progress(
                        f.id, x.id(), f.version + 1, c.order, c.sourceVersion, day, c.percent);
                d.daily.add(
                        new DayReport(
                                x.id(),
                                x.order(),
                                c.sourceVersion,
                                day,
                                c.percent,
                                actor.id(),
                                c.observed,
                                s.now(),
                                text(c.note)));
                f.items.set(
                        f.items.indexOf(x),
                        new Subitem(
                                x.id(),
                                x.title(),
                                x.equipment(),
                                x.location(),
                                x.backlog(),
                                x.backlogVersion(),
                                x.order(),
                                c.percent,
                                null,
                                null));
                if (d.started == null || day.isBefore(d.started)) d.started = day;
            }
            default -> throw denied();
        }
    }

    public static Network network(ProjectFile f, Dossier d, LocalDate today) {
        var progress = new HashMap<UUID, Integer>();
        for (var x : f.items) if (x.order() != null) progress.put(x.order(), x.percent());
        return Overhaul.progress(
                d.tasks,
                d.edges,
                progress,
                f.start == null
                        ? 0
                        : java.time.temporal.ChronoUnit.DAYS.between(f.start, today) + 1);
    }

    public List<String> conflicts(ProjectFile f, Dossier d, Network network) {
        var result = new LinkedHashSet<String>();
        var groups = new HashMap<UUID, UUID>();
        var byOrder = new HashMap<UUID, Subitem>();
        for (var x : f.items)
            if (x.order() != null) {
                byOrder.put(x.order(), x);
                groups.put(x.order(), assets.lockLocation(x.location()).positionGroupId());
            }
        // 只遍历网络的起止边界，避免按长工期逐日展开。
        var days = new TreeSet<Integer>();
        for (var t : d.tasks) {
            int begin = network.windows().get(t.order()).earliest();
            days.add(begin);
            days.add(begin + t.days());
        }
        var capacity = new HashMap<UUID, BigDecimal>();
        for (var t : d.tasks)
            if (!capacity.containsKey(t.executor()))
                capacity.put(t.executor(), pm.capacity(t.executor()));
        for (int day : days) {
            var load = new HashMap<UUID, BigDecimal>();
            var used = new HashMap<UUID, UUID>();
            for (var t : d.tasks) {
                int begin = network.windows().get(t.order()).earliest();
                if (day < begin || day >= begin + t.days()) continue;
                var group = groups.get(t.order());
                var x = byOrder.get(t.order());
                if (group != null
                        && used.putIfAbsent(group, x.equipment()) != null
                        && !x.equipment().equals(used.get(group)))
                    result.add("主备设备同时检修 · " + x.title());
                load.merge(t.executor(), t.hours(), BigDecimal::add);
            }
            load.forEach(
                    (unit, hours) -> {
                        var limit = capacity.get(unit);
                        if (limit == null) result.add("执行单位日负荷待核 · " + unit);
                        else if (hours.compareTo(limit) > 0)
                            result.add(
                                    "第 "
                                            + (day + 1)
                                            + " 天超负荷 · "
                                            + unit
                                            + " · "
                                            + hours
                                            + " / "
                                            + limit
                                            + " 小时");
                    });
        }
        return List.copyOf(result);
    }
}

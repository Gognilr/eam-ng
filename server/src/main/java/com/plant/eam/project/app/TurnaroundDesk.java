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
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.*;
import com.plant.eam.project.api.*;
import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.project.api.Turnaround.*;
import com.plant.eam.project.domain.Overhaul;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class TurnaroundDesk {
    private final ProjectStore s;
    private final TurnaroundRecords records;
    private final ScopePlanning plans;
    private final ProjectOriginalApi originals;
    private final StartupReview review;
    private final Handover handover;
    private final ProjectBacklogApi pm;
    private final JdbcTemplate db;
    private final OrgQueryApi org;
    private final MobileIdentityApi mobile;

    public TurnaroundDesk(
            ProjectStore s,
            TurnaroundRecords records,
            ScopePlanning plans,
            ProjectOriginalApi originals,
            StartupReview review,
            Handover handover,
            ProjectBacklogApi pm,
            JdbcTemplate db,
            OrgQueryApi org,
            MobileIdentityApi mobile) {
        this.s = s;
        this.records = records;
        this.plans = plans;
        this.originals = originals;
        this.review = review;
        this.handover = handover;
        this.pm = pm;
        this.db = db;
        this.org = org;
        this.mobile = mobile;
    }

    private static final Set<String> PLAN =
            Set.of(
                    "commander",
                    "propose",
                    "assess",
                    "freeze",
                    "scope",
                    "apply-scope",
                    "generate",
                    "network",
                    "daily");
    private static final Set<String> SITE =
            Set.of(
                    "meeting",
                    "issue",
                    "follow",
                    "resolve",
                    "link-order",
                    "blind-list",
                    "blind-update",
                    "blind-confirm",
                    "template",
                    "start-review",
                    "check",
                    "finding",
                    "conclude",
                    "decline",
                    "resource");
    private static final Set<String> MOBILE = Set.of("daily", "blind-update", "check", "finding");

    private static String right(String a) {
        return switch (a) {
            case "template", "commander" -> "config:edit";
            case "daily" -> "progress:report";
            case "blind-list", "blind-update", "blind-confirm" -> "blind:manage";
            case "start-review", "check", "finding", "conclude", "decline" -> "pssr:manage";
            case "new-asset",
                    "confirm-asset",
                    "create-asset",
                    "submit-asset",
                    "retire",
                    "archive" ->
                    "handover:manage";
            case "resource", "meeting" -> "ta:manage";
            default -> PLAN.contains(a) ? "ta:manage" : "project:manage";
        };
    }

    private boolean mid(ProjectFile f) {
        return "MID_ACCEPT".equals(f.status)
                || "EXECUTE".equals(f.status)
                        && !f.settings.stages().contains("MID_ACCEPT")
                        && !f.items.isEmpty()
                        && f.items.stream().allMatch(v -> v.completion() != null);
    }

    List<String> actions(ProjectFile f, Dossier d) {
        if (!s.writable(f)
                || f.approval != null
                || d.approval != null
                || f.changes.stream().anyMatch(v -> "PENDING_APPROVAL".equals(v.status())))
            return List.of();
        var list = new LinkedHashSet<String>();
        var actor = s.actor();
        boolean execute = "EXECUTE".equals(f.status);
        boolean planning = Set.of("DESIGN", "TENDER", "PREPARE", "EXECUTE").contains(f.status);
        if (f.settings.turnaround() && planning) {
            list.addAll(List.of("propose", "resource", "blind-list"));
            if (!d.frozen) list.add("commander");
            if (!d.frozen
                    && d.commander != null
                    && !d.pool.isEmpty()
                    && d.pool.stream().noneMatch(v -> "SUBMITTED".equals(v.status)))
                list.add("freeze");
            if (d.pool.stream()
                    .anyMatch(
                            v ->
                                    "SUBMITTED".equals(v.status)
                                            && org.specialtyCodes(actor.personId())
                                                    .contains(v.specialty))) list.add("assess");
            if (d.frozen) {
                if (d.pool.stream().anyMatch(v -> "APPROVED".equals(v.status)))
                    list.add("apply-scope");
                else list.add("scope");
                if (s.hasExternal("maint:wo:create")
                        && s.hasExternal("maint:wo:view")
                        && s.hasExternal("pm:proc:view")
                        && f.items.stream().anyMatch(x -> x.order() == null)) list.add("generate");
                if (!f.items.isEmpty() && f.items.stream().allMatch(x -> x.order() != null))
                    list.add("network");
            }
            if (execute) list.addAll(List.of("meeting", "issue"));
        }
        if (f.settings.turnaround()
                && (execute || mid(f))
                && "DRAFT".equals(d.pssr)
                && !d.blinds.isEmpty()) {
            if (d.blinds.stream().anyMatch(v -> !blindActions(actor.id(), v).isEmpty()))
                list.add("blind-update");
            if (d.blinds.stream()
                    .anyMatch(
                            v ->
                                    v.confirmedBy == null
                                            && Set.of("REMOVED", "RETAINED").contains(v.state)))
                list.add("blind-confirm");
        }
        if (execute
                && f.settings.turnaround()
                && d.tasks.size() == f.items.size()
                && d.tasks.stream()
                        .anyMatch(
                                t ->
                                        (actor.id().equals(f.manager)
                                                        || t.executor().equals(actor.orgUnitId()))
                                                && ProjectSources.find(f, t.item()).completion()
                                                        == null)) list.add("daily");
        if (!Set.of("CANCELLED", "REJECTED", "SUSPENDED").contains(f.status)) {
            for (var v : d.issues)
                if (v.closedBy == null && (v.check == null || s.has("pssr:manage"))) {
                    list.addAll(List.of("follow", "resolve"));
                    if (v.order == null
                            && !f.items.isEmpty()
                            && s.hasExternal("maint:wo:create")
                            && s.hasExternal("maint:wo:view")) list.add("link-order");
                }
        }
        if (planning || mid(f)) {
            if (!f.items.isEmpty() && "DRAFT".equals(d.pssr))
                list.addAll(List.of("requirements", "evidence"));
            if (f.settings.needsPssr() && "DRAFT".equals(d.pssr)) list.add("template");
        }
        if (mid(f)) {
            if (review.authorized() && "DRAFT".equals(d.pssr)) list.add("accept-item");
            if (f.settings.needsPssr()) {
                if (Set.of("DRAFT", "NOT_APPROVED").contains(d.pssr)
                        && StartupReview.reset(f, d)
                        && !f.items.isEmpty()
                        && d.accepted.size() == f.items.size()) list.add("start-review");
                if ("CHECKING".equals(d.pssr)) {
                    if (d.checks.stream()
                            .anyMatch(
                                    v ->
                                            actor.id().equals(v.person())
                                                    && !"PASS".equals(v.result())))
                        list.add("finding");
                    if (d.checks.stream()
                            .anyMatch(v -> actor.id().equals(v.person()) && v.result() == null))
                        list.add("check");
                    list.add("decline");
                    if (review.authorized() && StartupReview.complete(d)) list.add("conclude");
                }
            }
            if (review.authorized()
                    && d.accepted.size() == f.items.size()
                    && (!f.settings.needsPssr() || "APPROVED".equals(d.pssr)))
                list.add("final-stage");
        }
        if ("FINAL_ACCEPT".equals(f.status) && review.authorized()) {
            list.add("trial");
            if (d.trial != null) list.add("accept-project");
        }
        if ("HANDOVER".equals(f.status) && !d.archived && d.acceptance != null) {
            list.add("new-asset");
            if (d.required.isEmpty()) list.add("checklist");
            else if (s.hasExternal("asset:equipment:edit")) list.add("document");
            if ("RENEWAL".equals(f.type) && s.hasExternal("asset:change:apply")) list.add("retire");
            if (org.hasTag(actor.orgUnitId(), "EQUIP_MGMT")
                    && d.assets.stream().anyMatch(v -> v.confirmedBy == null))
                list.add("confirm-asset");
            if (s.hasExternal("asset:equipment:edit")
                    && d.assets.stream()
                            .anyMatch(v -> v.confirmedBy != null && v.equipment == null)) {
                list.add("submit-asset");
                if (d.assets.stream()
                        .anyMatch(v -> v.equipment == null && actor.id().equals(v.applicant)))
                    list.add("create-asset");
            }
            if (review.authorized()
                    && s.has("project:manage")
                    && Overhaul.complete(
                            d.required, d.documents.stream().map(Submission::category).toList()))
                list.add("archive");
        }
        if ("POST_EVAL".equals(f.status) && d.archived)
            list.addAll(List.of("evaluate-contractor", "evaluate"));
        return list.stream()
                .filter(a -> s.has(right(a)) && (actor.deviceId() == null || MOBILE.contains(a)))
                .toList();
    }

    private static List<String> blindActions(UUID actor, Blind b) {
        if (b.confirmedBy != null) return List.of();
        if ("WAIT_INSTALL".equals(b.state) && actor.equals(b.spec.installer()))
            return List.of("INSTALLED");
        if (!actor.equals(b.spec.remover())) return List.of();
        return switch (b.state) {
            case "INSTALLED" -> List.of("WAIT_REMOVE", "RETAINED");
            case "WAIT_REMOVE" -> List.of("REMOVED");
            default -> List.of();
        };
    }

    private static long days(LocalDate a, LocalDate b) {
        return java.time.temporal.ChronoUnit.DAYS.between(a, b) + 1;
    }

    public static TurnaroundSummary summary(ProjectView view, Dossier d) {
        var f = view.file();
        long plan = f.start == null || f.end == null ? 0 : days(f.start, f.end);
        Long actual = d.started == null || d.finished == null ? null : days(d.started, d.finished);
        return new TurnaroundSummary(
                plan,
                actual,
                actual == null ? null : actual - plan,
                view.expenses(),
                Overhaul.completed(
                        f.items.stream()
                                .filter(v -> v.completion() != null)
                                .map(Subitem::id)
                                .toList()),
                Overhaul.changeRate(d.baseline, d.applied),
                d.issues.stream().filter(i -> "SAFETY".equals(i.kind)).count(),
                d.issues.stream().filter(i -> "QUALITY".equals(i.kind)).count(),
                d.issues.stream().filter(i -> i.closedBy == null).count(),
                f.changes.stream().filter(v -> "DESIGN".equals(v.kind())).count(),
                f.changes.stream()
                        .filter(v -> "VISA".equals(v.kind()) && "APPROVED".equals(v.status()))
                        .count());
    }

    public TurnaroundBoard board(UUID id) {
        if (s.actor().deviceId() != null) throw denied();
        var f = s.get(id, false);
        var detail = originals.original(id, f.version);
        var d = records.visible(f);
        var network = ScopePlanning.network(f, d, s.today());
        var warnings = new ArrayList<>(plans.conflicts(f, d, network));
        if (!review.authorized()) warnings.add("现场许可、机具准用、解除隔离及验收授权依据待核。禁止开工或签批。");
        if (f.settings.turnaround() && !StartupReview.reset(f, d)) warnings.add("盲板清单未完成复位确认");
        if (!Overhaul.cleared(d.issues)) warnings.add("开车前必改项未销项");
        return new TurnaroundBoard(
                id,
                f.version,
                f.status,
                s.now(),
                d,
                network,
                summary(detail, d),
                records.controls(f),
                warnings,
                f.settings.needsPssr() ? review.template(f) : null,
                actions(f, d));
    }

    public byte[] demand(UUID id) throws java.io.IOException {
        var f = s.get(id, false);
        var d = records.visible(f);
        expect(f.settings.turnaround() && d.frozen && s.actor().deviceId() == null);
        var pending = f.items.stream().map(Subitem::backlog).filter(Objects::nonNull).toList();
        expect(!pending.isEmpty());
        return pm.demand(id, pending);
    }

    private void operate(UUID id, String action, UUID op, Input c, String credential) {
        var actor = s.require(right(action));
        var original = s.get(id, true);
        var d = records.visible(original);
        if (s.replay(op, id, "ta-" + action, c) != null) return;
        check(c.version != null);
        var view = originals.original(id, c.version);
        var f = view.file();
        String stage = f.status;
        expect(actions(f, d).contains(action));
        if (PLAN.contains(action)) plans.act(f, d, action, c);
        else if (SITE.contains(action)) {
            if ("conclude".equals(action) || "start-review".equals(action)) handover.validate(f, d);
            review.act(f, d, action, c, credential);
        } else handover.act(view, d, action, c, credential);
        records.persist(f, d, action, op, c, actor);
        if (!stage.equals(f.status)) {
            handover.after(f, action);
            s.notice(f, "project.project.stage-changed");
        }
        expect(actor.id().equals(s.require(right(action)).id()));
    }

    public TurnaroundBoard act(UUID id, String action, UUID op, Input input, String credential) {
        if (s.actor().deviceId() != null) throw denied();
        operate(id, action, op, input, credential);
        return board(id);
    }

    private CurrentUser device() {
        var u = s.actor();
        var t = mobile.currentTerminal();
        if (u.deviceId() == null
                || t == null
                || !u.deviceId().equals(t.deviceId())
                || !"ACTIVE".equals(t.status())
                || !Set.of("EX_PAD", "EX_PHONE").contains(t.deviceKind())
                || !t.deviceKind().equals(u.deviceKind())
                || !t.mode().equals(u.deviceMode())
                || !("SHARED".equals(t.mode()) && t.ownerOrgId() != null
                        || "PERSONAL".equals(t.mode())
                                && "EX_PHONE".equals(t.deviceKind())
                                && u.id().equals(t.ownerUserId()))) throw denied();
        return u;
    }

    public SiteWindow field(UUID id) {
        var u = device();
        var f = s.get(id, false);
        var d = records.visible(f);
        var a = actions(f, d);
        var blinds =
                s.has("blind:manage")
                        ? d.blinds.stream()
                                .filter(
                                        b ->
                                                u.orgUnitId().equals(f.owner)
                                                        || u.id().equals(b.spec.installer())
                                                        || u.id().equals(b.spec.remover()))
                                .map(
                                        b ->
                                                new SiteBlind(
                                                        b.id,
                                                        b.spec,
                                                        b.state,
                                                        b.confirmedBy != null,
                                                        b.history,
                                                        a.contains("blind-update")
                                                                ? blindActions(u.id(), b)
                                                                : List.of()))
                                .toList()
                        : List.<SiteBlind>of();
        var orders =
                d.tasks.stream()
                        .filter(
                                v ->
                                        s.has("progress:report")
                                                && (u.id().equals(f.manager)
                                                        || u.orgUnitId().equals(v.executor())))
                        .map(TaskPlan::order)
                        .toList();
        var active =
                a.contains("daily")
                        ? orders.stream().filter(records::reportable).toList()
                        : List.<UUID>of();
        return new SiteWindow(
                u.id(),
                u.deviceId(),
                id,
                f.version,
                s.now(),
                blinds,
                d.checks.stream()
                        .filter(v -> s.has("pssr:manage") && u.id().equals(v.person()))
                        .toList(),
                d.daily.stream().filter(v -> orders.contains(v.order())).toList(),
                active,
                a);
    }

    public SiteWindow record(UUID id, String action, UUID op, SiteNote note) {
        var u = device();
        if (!MOBILE.contains(action)
                || !u.id().equals(note.actor())
                || !u.deviceId().equals(note.device())) throw denied();
        var c = new Input();
        c.actor = u.id();
        c.device = u.deviceId();
        c.version = note.version();
        c.kind = note.kind();
        c.target = note.target();
        c.item = note.item();
        c.order = note.order();
        c.sourceVersion = note.sourceVersion();
        c.percent = note.percent();
        c.observed = note.observed();
        c.file = note.file();
        c.title = note.title();
        c.note = note.note();
        c.person = note.person();
        c.date = note.date();
        c.measure = note.measure();
        c.before = note.before();
        operate(id, action, op, c, null);
        return field(id);
    }

    public void remind() {
        for (var id :
                db.queryForList(
                        "select distinct project_id from project.turnaround order by project_id",
                        UUID.class)) {
            var f = s.raw(id, false);
            var d = records.read(id);
            if ("EXECUTE".equals(f.status)
                    && !ScopePlanning.network(f, d, s.today()).delayed().isEmpty())
                notify(f, "project.critical-task.delayed");
            if (!"CANCELLED".equals(f.status)
                    && d.issues.stream()
                            .anyMatch(v -> v.closedBy == null && v.due.isBefore(s.today())))
                notify(f, "project.issue.overdue");
        }
    }

    private void notify(ProjectFile f, String event) {
        if (db.update(
                        "insert into project.dispatch_notice(project_id,topic,business_day,created_at) values(?,?,?,?) on conflict do nothing",
                        f.id,
                        event,
                        s.today(),
                        s.now())
                == 1) s.notice(f, event);
    }
}

package com.plant.eam.project.app;

import static com.plant.eam.project.app.ProjectStore.*;
import static com.plant.eam.project.domain.ProjectRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.ProjectTransfer.*;
import com.plant.eam.moc.api.MocApi;
import com.plant.eam.moc.api.MocApi.CreateMocCmd;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.*;
import com.plant.eam.project.api.*;
import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class Engineering implements ProjectOriginalApi {
    private static final int COMPLETE_PERCENT = 100;

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<TurnaroundRecords> records;

    private final ProjectStore s;
    private final ProjectTypes types;
    private final ProjectSources sources;
    private final ProjectReadiness site;
    private final ProjectChanges changes;
    private final RuleEngine rules;
    private final ApprovalCompletionProofApi proofs;
    private final MocApi moc;
    private final Ids ids;
    private final JdbcTemplate db;
    private final UserQueryApi users;

    public Engineering(
            ProjectStore s,
            ProjectTypes types,
            ProjectSources sources,
            ProjectReadiness site,
            ProjectChanges changes,
            RuleEngine rules,
            ApprovalCompletionProofApi proofs,
            MocApi moc,
            Ids ids,
            JdbcTemplate db,
            UserQueryApi users) {
        this.s = s;
        this.types = types;
        this.sources = sources;
        this.site = site;
        this.changes = changes;
        this.rules = rules;
        this.proofs = proofs;
        this.moc = moc;
        this.ids = ids;
        this.db = db;
        this.users = users;
    }

    private static final String APPLY = "project:apply",
            MANAGE = "project:manage",
            PROGRESS = "progress:report",
            CHANGE = "change:apply";
    private static final Set<String> STOP = Set.of("CANCELLED", "REJECTED", "CLOSED");

    public ProjectBoard board() {
        var actor = s.require("project:view");
        var a = new ArrayList<String>();
        if (actor.deviceId() == null && s.has(APPLY)) a.add("create");
        if (actor.deviceId() == null && s.has("config:edit")) a.add("configure");
        return new ProjectBoard(s.list().stream().filter(site::visible).toList(), types.types(), a);
    }

    public ProjectView create(UUID op, Application application) {
        return view(sources.create(op, application));
    }

    private String right(String action) {
        return switch (action) {
            case "edit", "submit" -> APPLY;
            case "change", "submit-change", "cancel-change" -> CHANGE;
            case "progress", "milestone" -> PROGRESS;
            case "cancel" -> "project:cancel";
            default -> MANAGE;
        };
    }

    private List<String> actions(ProjectFile f) {
        if (!s.writable(f) || STOP.contains(f.status) || f.approval != null) return List.of();
        var result = new ArrayList<String>();
        boolean web = s.actor().deviceId() == null;
        boolean pending = f.changes.stream().anyMatch(v -> "PENDING_APPROVAL".equals(v.status()));
        if (!pending) result.add("cancel");
        if (f.status.equals("SUSPENDED")) result.add("resume");
        if (f.status.equals("APPLY")) result.addAll(List.of("edit", "submit"));
        if (Set.of("DESIGN", "TENDER", "PREPARE", "EXECUTE", "MID_ACCEPT").contains(f.status)) {
            if (!pending) {
                result.add("suspend");
                var stages = f.settings.stages();
                int position = stages.indexOf(f.status);
                if (position > 0
                        && !Set.of("APPLY", "APPROVAL").contains(stages.get(position - 1))
                        && f.items.stream().noneMatch(x -> x.order() != null))
                    result.add("return-stage");
                if (!"MID_ACCEPT".equals(f.status) && !"EXECUTE".equals(f.status))
                    result.add("next-stage");
                if ("EXECUTE".equals(f.status)
                        && !f.items.isEmpty()
                        && f.items.stream().allMatch(x -> x.completion() != null))
                    result.add("next-stage");
            }
            if ("MILESTONE".equals(f.settings.progress())) result.add("milestone");
            if (!f.settings.turnaround() && !f.status.equals("MID_ACCEPT")) result.add("subitem");
            switch (f.status) {
                case "DESIGN" -> result.add("design");
                case "TENDER" -> result.add("contract");
                case "PREPARE" -> {
                    if (f.contracts.isEmpty()
                            || f.contracts.stream().anyMatch(c -> c.company() == null))
                        result.add("contract");
                    if (f.reviews.isEmpty() || !"SUBMITTED".equals(f.reviews.getLast().result()))
                        result.add("proposal");
                    else if (!f.reviews.getLast().submittedBy().equals(s.actor().id()))
                        result.add("review");
                    if (ProjectReadiness.reviewed(f)) result.add("briefing");
                    result.add("machine");
                }
                case "EXECUTE" -> {
                    if (!f.settings.turnaround()
                            && s.hasExternal("maint:wo:create")
                            && s.hasExternal("maint:wo:view")
                            && f.items.stream().anyMatch(i -> i.order() == null))
                        result.add("order");
                    result.addAll(
                            List.of(
                                    "change",
                                    "progress",
                                    "intermediate",
                                    "machine",
                                    "safety-note"));
                    if (f.changes.stream().anyMatch(c -> "DRAFT".equals(c.status())))
                        result.addAll(List.of("submit-change", "cancel-change"));
                }
                case "MID_ACCEPT" -> result.add("intermediate");
            }
            if (!f.contracts.isEmpty()) result.add("allocate");
            if ("EX_PAD".equals(s.actor().deviceKind())
                    && (s.has(MANAGE) || s.has(CHANGE))
                    && (f.briefings.stream()
                                    .anyMatch(
                                            b ->
                                                    b.revision() == f.reviews.size()
                                                            && !b.signed()
                                                                    .containsAll(b.attendees()))
                            || f.acceptance.stream().anyMatch(a -> a.signature() == null)
                            || f.changes.stream()
                                    .anyMatch(c -> c.person() != null && c.signature() == null)))
                result.add("sign");
        }
        if (f.settings.turnaround()) {
            result.removeAll(List.of("progress", "order"));
            if (records.getObject().read(f.id).pool.stream()
                    .anyMatch(l -> !"REJECTED".equals(l.status) && !"REMOVED".equals(l.status)))
                result.removeAll(List.of("cancel", "return-stage"));
        }
        if (f.status.equals("EXECUTE") && !f.settings.stages().contains("MID_ACCEPT"))
            result.remove("next-stage");
        if (Set.of("FINAL_ACCEPT", "HANDOVER", "POST_EVAL").contains(f.status))
            result.remove("cancel");
        return result.stream()
                .filter(
                        a ->
                                a.equals("sign")
                                        || s.has(right(a))
                                                && (web
                                                        || Set.of(
                                                                        "progress",
                                                                        "milestone",
                                                                        "intermediate",
                                                                        "safety-note")
                                                                .contains(a)))
                .toList();
    }

    private long delay(Milestone m) {
        return java.time.temporal.ChronoUnit.DAYS.between(
                m.planned(), m.actual() == null ? s.today() : m.actual());
    }

    public ProjectView view(UUID id) {
        var f = s.get(id, false);
        if (!site.visible(f)) throw hidden();
        var orders = site.orders(f);
        var dates = new LinkedHashMap<UUID, Long>();
        for (var m : f.milestones) dates.put(m.id(), delay(m));
        return new ProjectView(
                f,
                actions(f),
                s.history(id),
                site.readiness(f, orders),
                dates,
                changes.expense(f, orders),
                orders);
    }

    public ProjectView original(UUID id, int expectedVersion) {
        var detail = view(id);
        expect(detail.file().version == expectedVersion);
        return detail;
    }

    private void gate(ProjectFile f, String gate) {
        var facts = new LinkedHashMap<String, Object>();
        facts.put("project.type", f.type);
        facts.put("project.ownerOrgId", f.owner);
        facts.put("ownerOrgId", f.owner);
        facts.put("project.estInvestment", f.estimate);
        facts.put("gate", gate);
        if (f.specialty != null) facts.put("equipment.specialtyCode", f.specialty);
        f.approval =
                s.start(
                        DOC,
                        f.id,
                        f.number,
                        f.title,
                        gate,
                        "PRJ_FLOW",
                        f.flowPin,
                        facts,
                        s.actor().id());
        f.approvalGate = gate;
        f.status = gate;
    }

    private void submit(ProjectFile f) {
        check(
                f.manager != null
                        && users.user(f.manager).filter(UserRef::active).isPresent()
                        && f.estimate != null
                        && f.start != null
                        && f.end != null);
        var pins = rules.pin(List.of("PRJ_FLOW", "PRJ_CHANGE_FLOW"));
        f.flowPin = pins.get("PRJ_FLOW");
        f.changePin = pins.get("PRJ_CHANGE_FLOW");
        expect(f.flowPin != null && f.changePin != null);
        gate(f, "APPROVAL");
    }

    private void advance(ProjectFile f) {
        switch (f.status) {
            case "DESIGN" -> {
                expect(f.design != null && f.budget != null);
                if (f.settings.designApproval()) {
                    gate(f, "DESIGN");
                    return;
                }
            }
            case "TENDER" -> expect(!f.contracts.isEmpty());
            case "PREPARE" -> {
                site.prepare(f);
                if (f.settings.turnaround()) expect(records.getObject().prepared(f));
            }
            case "EXECUTE" -> {
                expect(records.getObject().readyForAcceptance(f));
                expect(
                        !f.items.isEmpty()
                                && f.items.stream().allMatch(x -> x.completion() != null)
                                && site.orders(f).stream().allMatch(w -> w.holdReleased())
                                && f.changes.stream()
                                        .noneMatch(
                                                c ->
                                                        Set.of("DRAFT", "PENDING_APPROVAL")
                                                                .contains(c.status())));
                expect("MID_ACCEPT".equals(next(f.settings.stages(), f.status)));
            }
            default -> throw conflict();
        }
        f.status = next(f.settings.stages(), f.status);
    }

    @org.springframework.modulith.events.ApplicationModuleListener(
            condition = ApprovalDelivery.REPLAY_OR + "#p0.docType() == 'PROJECT'")
    public void decided(ApprovalCompleted e) {
        if (!DOC.equals(e.docType())) return;
        var f = s.raw(e.docId(), true);
        if (f.approval == null
                || !f.approval.equals(e.instanceId())
                || !f.status.equals(e.gateCode())
                || !f.status.equals(f.approvalGate)) return;
        var proof = proofs.prove(e).orElseThrow(ProjectStore::conflict);
        proof.verify();
        f.approval = null;
        f.opinion = e.lastOpinion();
        if (e.result() == ApprovalResult.APPROVED) f.status = next(f.settings.stages(), f.status);
        else if ("APPROVAL".equals(f.status))
            f.status = e.result() == ApprovalResult.REJECTED ? "REJECTED" : "APPLY";
        else f.design = null;
        s.save(f, "approval", proof.completionId(), e, null);
        if ("DESIGN".equals(f.status) && f.settings.needsMoc() && f.moc == null) {
            f.mocVersion = f.version;
            f.moc = moc.createFromSource(new CreateMocCmd(DOC, f.id, f.version));
            expect(f.moc != null);
            s.save(f, "attach-moc", ids.newId(), Map.of("moc", f.moc), null);
        }
        proof.verify();
        s.notice(f, "project.project.stage-changed");
    }

    private void milestone(ProjectFile f, ProjectCommand c) {
        check(
                c.date() != null
                        && c.percent() != null
                        && c.percent() >= 0
                        && c.percent() <= COMPLETE_PERCENT
                        && (c.percent() == COMPLETE_PERCENT) == (c.actual() != null)
                        && (c.actual() == null || !c.actual().isAfter(s.today())));
        var old =
                c.target() == null
                        ? null
                        : f.milestones.stream()
                                .filter(m -> m.id().equals(c.target()))
                                .findFirst()
                                .orElseThrow(ProjectStore::hidden);
        if (old != null) f.milestones.remove(old);
        f.milestones.add(
                new Milestone(
                        old == null ? ids.newId() : old.id(),
                        text(c.note()),
                        c.date(),
                        c.actual(),
                        c.percent(),
                        null));
    }

    private void progress(ProjectFile f, ProjectCommand c) {
        var x = ProjectSources.find(f, c.item());
        expect(
                x.order() != null
                        && c.percent() != null
                        && c.percent() >= 0
                        && c.percent() < COMPLETE_PERCENT
                        && x.completion() == null);
        var w =
                site.orders(f).stream()
                        .filter(order -> order.id().equals(x.order()))
                        .findFirst()
                        .orElseThrow(ProjectStore::hidden);
        expect(
                "IN_PROGRESS".equals(w.state())
                        && c.sourceVersion() != null
                        && w.version() == c.sourceVersion());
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
                        c.percent(),
                        null,
                        null));
    }

    public ProjectView act(UUID id, String action, UUID op, ProjectCommand c) {
        var user = s.require(right(action));
        var f = s.get(id, true);
        if (s.replay(op, id, action, c) != null) return view(id);
        expect(c.version() == f.version && site.visible(f) && actions(f).contains(action));
        String prior = f.status;
        switch (action) {
            case "edit" -> sources.define(f, c.application());
            case "submit" -> submit(f);
            case "next-stage" -> advance(f);
            case "return-stage" -> {
                f.notes.add(text(c.note()));
                f.status = f.settings.stages().get(f.settings.stages().indexOf(f.status) - 1);
                if (!f.reviews.isEmpty())
                    f.reviews.add(
                            new Review(
                                    f.reviews.size() + 1,
                                    "阶段退回",
                                    user.id(),
                                    "RETURNED",
                                    user.id(),
                                    c.note()));
            }
            case "cancel" -> {
                f.notes.add(text(c.note()));
                f.status = "CANCELLED";
            }
            case "suspend" -> {
                f.notes.add(text(c.note()));
                f.previous = f.status;
                f.status = "SUSPENDED";
            }
            case "resume" -> {
                f.notes.add(text(c.note()));
                f.status = f.previous;
                f.previous = null;
            }
            case "design" -> {
                check(c.amount() != null && c.amount().signum() >= 0);
                f.budget = c.amount();
                f.design = text(c.note());
                f.budgetNote = c.reference();
            }
            case "contract" -> changes.register(f, c);
            case "proposal" ->
                    f.reviews.add(
                            new Review(
                                    f.reviews.size() + 1,
                                    text(c.note()),
                                    user.id(),
                                    "SUBMITTED",
                                    null,
                                    null));
            case "review" -> site.review(f, c);
            case "briefing" -> site.briefing(f, c);
            case "machine" -> site.machine(f, c);
            case "subitem" -> sources.item(f, c);
            case "order" -> {
                site.prepare(f);
                sources.order(f, c.item());
            }
            case "milestone" -> milestone(f, c);
            case "progress" -> progress(f, c);
            case "change" -> changes.draft(f, c);
            case "submit-change", "cancel-change" ->
                    changes.submit(f, c.target(), action.equals("cancel-change"));
            case "allocate" -> changes.allocate(f, c, changes.expense(f, site.orders(f)));
            case "intermediate" -> site.accept(f, c);
            case "safety-note" -> f.notes.add(text(c.note()));
            default -> throw denied();
        }
        s.save(f, action, op, c, user);
        if (action.equals("change") && "DESIGN".equals(c.kind()) && Boolean.TRUE.equals(c.flag())) {
            changes.attachMoc(f);
            s.save(
                    f,
                    "attach-change-moc",
                    ids.newId(),
                    Map.of("id", f.changes.getLast().id()),
                    user);
        }
        if (!prior.equals(f.status)) s.notice(f, "project.project.stage-changed");
        return view(id);
    }

    public void remind() {
        for (var id :
                db.queryForList(
                        "select id from project.project where status in ('DESIGN','TENDER','PREPARE','EXECUTE') order by id",
                        UUID.class)) {
            var f = s.raw(id, true);
            if (f.milestones.stream()
                    .noneMatch(
                            m ->
                                    m.actual() == null
                                            && delay(m) > 0
                                            && !s.today().equals(m.notified()))) continue;
            f.milestones.replaceAll(
                    m ->
                            m.actual() == null && delay(m) > 0
                                    ? new Milestone(
                                            m.id(),
                                            m.title(),
                                            m.planned(),
                                            null,
                                            m.percent(),
                                            s.today())
                                    : m);
            s.save(f, "delayed", ids.newId(), Map.of("date", s.today()), null);
            s.notice(f, "project.milestone.delayed");
        }
    }

    public ProjectView byOrder(UUID id) {
        s.require("project:view");
        return view(
                s.list().stream()
                        .filter(site::visible)
                        .filter(
                                f ->
                                        "WO".equals(f.sourceType) && id.equals(f.sourceId)
                                                || f.items.stream()
                                                        .anyMatch(i -> id.equals(i.order())))
                        .findFirst()
                        .orElseThrow(ProjectStore::hidden)
                        .id);
    }

    public void returnAfterHandover(UUID project, UUID item, int version) {
        s.require("project:manage");
        var f = s.get(project, true);
        expect(site.visible(f) && f.version == version);
        var row = ProjectSources.find(f, item);
        expect(row.completion() != null);
        expect(sources.returnResult(f, row));
    }
}

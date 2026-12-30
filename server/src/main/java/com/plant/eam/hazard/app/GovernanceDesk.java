package com.plant.eam.hazard.app;

import static com.plant.eam.hazard.api.HazardModel.*;
import static com.plant.eam.hazard.api.PreventionModel.*;
import static com.plant.eam.hazard.app.HazardAccess.*;
import static com.plant.eam.hazard.app.PreventionStore.*;
import static com.plant.eam.hazard.domain.GovernanceRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.hazard.api.HazardMilestone;
import com.plant.eam.inspection.api.HazardOriginApi;
import com.plant.eam.maint.api.RectificationApi;
import com.plant.eam.notify.api.*;
import com.plant.eam.pm.api.HazardBacklogApi;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按单据属地、人员、版本、原机和当前动作逐一复核，后台只接原审批实例或已证明的整改动作")
public class GovernanceDesk implements com.plant.eam.lifecycle.spi.ProjectTransfer.Sender {
    private static final int NOTE_LENGTH = 500;

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<com.plant.eam.lifecycle.spi.ProjectTransfer> projects;

    public String sourceType() {
        return "HAZARD";
    }

    public com.plant.eam.lifecycle.spi.ProjectTransfer.Source original(UUID id, int version) {
        var p = s.actor(false, VIEW);
        access.write(id);
        var row = intake.get(p, id);
        if (row.version() != version
                || !row.availableActions().contains("convert-project")
                || state(id).target() != null) throw changed();
        return new com.plant.eam.lifecycle.spi.ProjectTransfer.Source(
                "HAZARD",
                id,
                version,
                row.equipmentId(),
                row.locationId(),
                row.description(),
                null);
    }

    private final PreventionStore s;
    private final JdbcTemplate db;
    private final HazardAccess access;
    private final HazardService intake;
    private final HazardPhotos photos;
    private final HazardSignatures signatures;
    private final HazardViolations violations;
    private final PreventionLedger ledger;
    private final RuleEngine rules;
    private final RectificationApi orders;
    private final HazardBacklogApi backlog;
    private final ObjectProvider<ApprovalService> approvals;
    private final ApprovalCompletionProofApi proofs;
    private final HazardOriginApi origins;

    GovernanceDesk(
            PreventionStore s,
            HazardService intake,
            HazardPhotos photos,
            HazardSignatures signatures,
            HazardViolations violations,
            PreventionLedger ledger,
            RuleEngine rules,
            RectificationApi orders,
            HazardBacklogApi backlog,
            ObjectProvider<ApprovalService> approvals,
            ApprovalCompletionProofApi proofs,
            HazardOriginApi origins) {
        this.s = s;
        db = s.db;
        access = s.access;
        this.intake = intake;
        this.photos = photos;
        this.signatures = signatures;
        this.violations = violations;
        this.ledger = ledger;
        this.rules = rules;
        this.orders = orders;
        this.backlog = backlog;
        this.approvals = approvals;
        this.proofs = proofs;
        this.origins = origins;
    }

    record State(
            boolean major,
            boolean supervised,
            OffsetDateTime temp,
            List<UUID> after,
            UUID target,
            String type,
            UUID approval) {}

    private State state(UUID id) {
        return db
                .query(
                        "select major,supervised,temp_at,after_ids,target_id,target_type,approval_id from hazard.hazard where id=?",
                        (q, n) ->
                                new State(
                                        q.getBoolean(1),
                                        q.getBoolean(2),
                                        q.getObject(3, OffsetDateTime.class),
                                        List.of((UUID[]) q.getArray(4).getArray()),
                                        q.getObject(5, UUID.class),
                                        q.getString(6),
                                        q.getObject(7, UUID.class)),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(HazardAccess::missing);
    }

    private Optional<Decision> policy(String level, String category) {
        return rules.suggestion(
                "HAZARD_LEVEL_POLICY",
                new Facts(Map.of("hazard.level", level, "hazard.categoryCode", category)));
    }

    void verifyPolicy(HazardDecision cmd) {
        policy(cmd.levelCode(), cmd.categoryCode())
                .ifPresent(
                        d -> {
                            if (Boolean.TRUE.equals(d.outputs().get("needTempMeasures"))
                                    && !Boolean.TRUE.equals(cmd.temporary())) throw bad();
                        });
    }

    private boolean acceptor(UserPrincipal p, HazardView row) {
        return policy(row.levelCode(), row.categoryCode())
                .map(
                        d ->
                                ledger.resolve(
                                                d.versionId(),
                                                d.outputs().get("acceptor"),
                                                row.ownerOrgId(),
                                                row.respOrgId())
                                        .contains(p.userId()))
                .orElse(false);
    }

    private boolean responsible(UserPrincipal p, HazardView row) {
        return p.personId().equals(row.respPersonId())
                && s.org.currentPostOrgUnitIds(p.personId()).contains(row.respOrgId())
                && "ACTIVE".equals(s.org.person(p.personId()).status())
                && "ACTIVE".equals(s.org.unit(row.respOrgId()).status());
    }

    void actions(UserPrincipal p, HazardView row) {
        boolean web = p.deviceId() == null;
        var a = row.availableActions();
        var st = state(row.id());
        if (!access.covers(p, row.ownerOrgId(), true)
                && (row.respOrgId() == null || !access.covers(p, row.respOrgId(), true))) return;
        if (web
                && "SNAPSHOT".equals(row.source())
                && access.has(p, RATE)
                && s.status.isEnabled(ACT)) a.add("rate-act");
        switch (row.status()) {
            case "PENDING_MAJOR_CONFIRM" -> {
                if (web && access.has(p, CONFIRM)) a.addAll(List.of("confirm-major", "downgrade"));
                if (web && intake.assigned(p, row)) a.add("reject-major");
            }
            case "PENDING_PLAN" -> {
                if (web && responsible(p, row)) a.add("submit-plan");
            }
            case "PENDING_RECTIFY", "RECTIFYING" -> {
                if (web && intake.assigned(p, row)) a.add("reassign");
                if (!responsible(p, row) || st.major() && !st.supervised()) return;
                a.add("record-temp-measures");
                if (st.target() == null
                        && (!Boolean.TRUE.equals(row.temporary()) || st.temp() != null))
                    a.add("complete");
                if (web && row.equipmentId() != null && convertible(row.status(), st.temp())) {
                    a.add("precheck-convert");
                    if (st.target() == null
                            && access.has(p, "project:project:apply")
                            && access.has(p, "project:project:view")
                            && projects.getIfUnique() != null) a.add("convert-project");
                    if (access.has(p, "maint:wo:create") && access.has(p, "maint:wo:view"))
                        a.add("convert-work");
                    if (access.has(p, "pm:backlog:edit") && access.has(p, "pm:backlog:view"))
                        a.add("convert-backlog");
                }
            }
            case "PENDING_ACCEPT", "PENDING_EVALUATION" -> {
                if (st.after().isEmpty() && responsible(p, row)) a.add("add-photos");
                if (st.major() && web && access.has(p, EVALUATE)) {
                    a.add("evaluate-fail");
                    if (!st.after().isEmpty() && st.supervised()) a.add("evaluate-pass");
                } else if (!st.major() && acceptor(p, row)) {
                    a.add("accept-fail");
                    if (!st.after().isEmpty()) a.add("accept");
                }
            }
            default -> {}
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<com.plant.eam.file.api.FileApi> images;

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<HazardSummary> links;

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.context.ApplicationEventPublisher events;

    public com.plant.eam.inspection.api.AnomalyModel.AnomalyThumbnail photo(UUID id, UUID fileId) {
        var actor = s.actor(true, VIEW);
        var row = intake.get(actor, id);
        if (!row.photoIds().contains(fileId) && !state(id).after().contains(fileId))
            throw missing();
        var payload = images.getObject().content(fileId, true);
        if (payload.mimeType() == null
                || !payload.mimeType().startsWith("image/")
                || actor != s.actor(true, VIEW)
                || !access.visible(actor, id)) throw missing();
        return new com.plant.eam.inspection.api.AnomalyModel.AnomalyThumbnail(
                payload.mimeType(), Base64.getEncoder().encodeToString(payload.content()));
    }

    public HazardHistory history(boolean mobile, UUID id) {
        var p = s.actor(mobile, VIEW);
        var row = intake.get(p, id);
        var st = state(id);
        var trail =
                db.query(
                        """
            select a.doc_version,a.action,a.stage,a.created_at,a.created_by,g.note,g.files,g.signature_id,g.evidence
            from hazard.intake_action a left join hazard.governance_log g on a.hazard_id=g.hazard_id and a.doc_version=g.doc_version
            where a.hazard_id=? order by a.doc_version
            """,
                        (q, n) ->
                                new HazardTrail(
                                        q.getInt(1),
                                        q.getString(2),
                                        q.getString(3),
                                        q.getObject(4, OffsetDateTime.class),
                                        q.getObject(5, UUID.class),
                                        q.getString(6),
                                        q.getArray(7) == null
                                                ? List.of()
                                                : List.of((UUID[]) q.getArray(7).getArray()),
                                        q.getObject(8, UUID.class),
                                        "rate-act".equals(q.getString(2)) && !access.has(p, RANK)
                                                ? null
                                                : q.getString(9)),
                        id);
        var balances =
                access.has(p, "contractor:person:view")
                                && access.has(p, "contractor:company:view")
                                && access.has(p, "sys:person:view")
                        ? violations.read(p, id)
                        : List.<ViolationBalance>of();
        if (!access.visible(p, id)
                || p != s.actor(mobile, VIEW)
                || trail.isEmpty()
                || trail.getLast().version() != row.version()) throw changed();
        boolean show =
                st.target() != null
                        && access.has(
                                p,
                                "WO".equals(st.type())
                                        ? "maint:wo:view"
                                        : "PROJECT".equals(st.type())
                                                ? "project:project:view"
                                                : "pm:backlog:view")
                        && access.read(st.type(), st.target());
        return new HazardHistory(
                row,
                trail,
                balances,
                show ? st.target() : null,
                st.type(),
                st.approval(),
                st.supervised(),
                st.temp(),
                st.after());
    }

    public HazardReceipt govern(
            boolean mobile, UUID id, String action, UUID key, Governance cmd, String credential) {
        var p = s.actor(mobile, VIEW);
        if (mobile
                && !Set.of(
                                "record-temp-measures",
                                "complete",
                                "add-photos",
                                "accept",
                                "accept-fail")
                        .contains(action)) throw denied();
        var binding = s.hash("govern/" + id + "/" + action, cmd);
        var prior = intake.replay(key, p, binding);
        if (prior != null) return prior;
        db.queryForList("select id from hazard.hazard where id=? for update", UUID.class, id);
        access.write(id);
        var row = intake.get(p, id);
        if (row.version() != cmd.version() || !row.availableActions().contains(action))
            throw changed();
        var st = state(id);
        var actor = p.userId();
        var now = s.now();
        String next = row.status();
        Object evidence = cmd;
        UUID signed = null;
        JsonNode content = null;
        var files = cmd.evidence().stream().map(HazardPhoto::fileId).toList();
        if (!files.isEmpty()) {
            check(
                    Set.of(
                                    "submit-plan",
                                    "evaluate-pass",
                                    "evaluate-fail",
                                    "complete",
                                    "add-photos")
                            .contains(action));
            check(Collections.disjoint(files, row.photoIds()));
            photos.bind(
                    actor,
                    mobile,
                    id,
                    cmd.evidence(),
                    !Set.of("complete", "add-photos").contains(action));
        }
        switch (action) {
            case "rate-act" -> ledger.rate(row, actor, cmd);
            case "confirm-major" -> {
                var hits = new ArrayList<Criterion>();
                for (String code : criteria(cmd.criteria()))
                    hits.add(
                            db
                                    .query(
                                            """
                    select content,standard_version,version from hazard.major_criteria where code=? and enabled for share
                    """,
                                            (q, n) ->
                                                    new Criterion(
                                                            code,
                                                            q.getString(1),
                                                            q.getString(2),
                                                            true,
                                                            q.getInt(3)),
                                            code)
                                    .stream()
                                    .findFirst()
                                    .orElseThrow(HazardAccess::missing));
                evidence = hits;
                db.update("update hazard.hazard set major=true where id=?", id);
                ledger.major(row, actor);
                next = "PENDING_PLAN";
            }
            case "reject-major" -> {
                check(text(cmd.note()).length() <= NOTE_LENGTH);
                violations.reverse(p, id);
                db.update("update hazard.hazard set reason=? where id=?", cmd.note(), id);
                next = "NOT_HAZARD";
            }
            case "downgrade" -> {
                String level = text(cmd.level());
                check(!"MAJOR".equals(level));
                s.catalog.requireEnabledForReference("HAZARD_LEVEL", level);
                boolean temp =
                        policy(level, row.categoryCode())
                                .map(d -> Boolean.TRUE.equals(d.outputs().get("needTempMeasures")))
                                .orElse(false);
                db.update(
                        "update hazard.hazard set level_code=?,temporary=(temporary or ?) where id=?",
                        level,
                        temp,
                        id);
                next = "PENDING_RECTIFY";
            }
            case "submit-plan" -> {
                plan(cmd.commitments(), files.size());
                var facts =
                        Map.<String, Object>of(
                                "hazard.ownerOrgId",
                                row.ownerOrgId(),
                                "hazard.categoryCode",
                                row.categoryCode());
                String rule = "HAZARD_MAJOR_FLOW";
                var pinned = rules.pin(List.of(rule)).get(rule);
                if (pinned == null) throw changed();
                var decision = rules.evaluateAndLog(rule, pinned, new Facts(facts), DOC, id);
                var flow = text((String) decision.outputs().get("flowCode"));
                var instance =
                        approvals
                                .getObject()
                                .start(
                                        new StartApproval(
                                                DOC,
                                                id,
                                                row.no(),
                                                "重大隐患治理方案",
                                                "APPROVAL",
                                                flow,
                                                facts,
                                                actor));
                if (instance == null) throw changed();
                db.update(
                        "update hazard.hazard set approval_id=?,approval_version=version+1 where id=?",
                        instance,
                        id);
                evidence = Map.of("plan", cmd, "rule", pinned, "instance", instance);
                next = "PLAN_APPROVAL";
            }
            case "record-temp-measures" ->
                    db.update(
                            "update hazard.hazard set temp_at=?,temp_note=? where id=?",
                            now,
                            text(cmd.note()),
                            id);
            case "reassign" -> {
                text(cmd.note());
                check(cmd.org() != null && cmd.dueAt() != null && cmd.dueAt().isAfter(now));
                s.requirePerson(p, cmd.person(), cmd.org());
                db.update(
                        "update hazard.hazard set resp_org_id=?,resp_person_id=?,due_at=? where id=?",
                        cmd.org(),
                        cmd.person(),
                        cmd.dueAt(),
                        id);
                evidence =
                        Map.of(
                                "oldOrg",
                                row.respOrgId(),
                                "oldPerson",
                                row.respPersonId(),
                                "oldDeadline",
                                row.dueAt(),
                                "new",
                                cmd);
            }
            case "precheck-convert" -> {
                if (!convertible(row.status(), st.temp())) throw changed();
                return new HazardReceipt(id, row.no(), row.status(), row.version());
            }
            case "convert-work", "convert-backlog", "convert-project" -> {
                if (!convertible(row.status(), st.temp()) || st.target() != null) throw changed();
                UUID target;
                String type;
                int version;
                if ("convert-project".equals(action)) {
                    target = projects.getObject().receive(DOC, id, row.version());
                    type = "PROJECT";
                    version = 0;
                } else if ("convert-work".equals(action)) {
                    check(row.locationId() != null && text(cmd.note()).length() <= NOTE_LENGTH);
                    var work =
                            orders.draft(
                                    id,
                                    row.version(),
                                    row.equipmentId(),
                                    row.locationId(),
                                    row.foundAt(),
                                    cmd.note(),
                                    text(cmd.level()));
                    target = work.id();
                    version = work.version();
                    type = "WO";
                } else {
                    check(
                            cmd.backlog() != null
                                    && row.equipmentId().equals(cmd.backlog().equipment()));
                    target = backlog.fromHazard(id, row.version(), cmd.backlog());
                    type = "PM_BACKLOG";
                    version = 0;
                }
                if (target == null) throw changed();
                links.getObject().linkTarget(actor, id, type, target);
                db.update(
                        "update hazard.hazard set target_type=?,target_id=?,target_version=? where id=?",
                        type,
                        target,
                        version,
                        id);
                evidence = Map.of("request", cmd, "targetType", type, "targetVersion", version);
                next = "RECTIFYING";
            }
            case "complete", "add-photos" -> {
                text(cmd.note());
                check(!files.isEmpty() && !row.photoIds().isEmpty() && st.after().isEmpty());
                db.update(
                        "update hazard.hazard set after_ids=?::uuid[],finished_at=coalesce(finished_at,?) where id=?",
                        files.toArray(UUID[]::new),
                        now,
                        id);
                next = pending(st.major());
            }
            case "accept", "accept-fail", "evaluate-pass", "evaluate-fail" -> {
                boolean pass = Set.of("accept", "evaluate-pass").contains(action);
                next = outcome(pass, cmd.note());
                if (pass) {
                    check(!row.photoIds().isEmpty() && !st.after().isEmpty());
                    if (st.major()) check(st.supervised() && !files.isEmpty());
                    else {
                        content =
                                s.json.valueToTree(
                                        Map.of(
                                                "id",
                                                id,
                                                "version",
                                                row.version(),
                                                "no",
                                                row.no(),
                                                "before",
                                                row.photoIds(),
                                                "after",
                                                st.after(),
                                                "opinion",
                                                cmd.note(),
                                                "actor",
                                                actor,
                                                "measures",
                                                row.measures()));
                        signed = signatures.sign(p, id, content, credential);
                    }
                    db.update("update hazard.hazard set closed_at=? where id=?", now, id);
                } else reset(id);
            }
            default -> throw bad();
        }
        var result =
                advance(
                        id,
                        row.version(),
                        next,
                        action,
                        p.userId(),
                        p.deviceId(),
                        key,
                        binding,
                        cmd.note(),
                        files,
                        evidence,
                        signed,
                        content);
        s.guard(
                p,
                VIEW,
                () -> {
                    if (!access.visible(p, id)) throw missing();
                    access.write(id);
                    switch (action) {
                        case "rate-act" -> require(p, RATE);
                        case "confirm-major", "downgrade" -> require(p, CONFIRM);
                        case "evaluate-pass", "evaluate-fail" -> require(p, EVALUATE);
                        case "reject-major", "reassign" -> {
                            if (!intake.assigned(p, row)) throw denied();
                        }
                        case "accept", "accept-fail" -> {
                            if (!acceptor(p, row)) throw denied();
                        }
                        default -> {
                            if (!responsible(p, row)) throw denied();
                        }
                    }
                });
        return result;
    }

    private void require(UserPrincipal p, String code) {
        if (!access.has(p, code)) throw denied();
    }

    private void reset(UUID id) {
        db.update(
                """
            update hazard.hazard set target_id=null,target_type=null,target_version=null,after_ids='{}',
                finished_at=null,temp_at=null,temp_note=null where id=?
            """,
                id);
    }

    private HazardReceipt advance(
            UUID id,
            int version,
            String next,
            String action,
            UUID actor,
            UUID device,
            UUID key,
            String hash,
            String note,
            List<UUID> files,
            Object evidence,
            UUID signed,
            JsonNode content) {
        var at = s.now();
        if (db.update(
                        "update hazard.hazard set status=?,version=version+1,updated_at=?,updated_by=? where id=? and version=?",
                        next,
                        at,
                        actor,
                        id,
                        version)
                != 1) throw changed();
        db.update(
                """
            insert into hazard.intake_action(created_at,created_by,device_id,hazard_id,action,op_id,binding,stage,doc_version)
            values(?,?,?,?,?,?,?,?,?)
            """,
                at,
                actor,
                device,
                id,
                action,
                key,
                hash,
                next,
                version + 1);
        db.update(
                """
            insert into hazard.governance_log(created_at,created_by,hazard_id,doc_version,note,files,evidence,signature_id,signed_content)
            values(?,?,?,?,?,?::uuid[],?::jsonb,?,?::jsonb)
            """,
                at,
                actor,
                id,
                version + 1,
                note,
                files.toArray(UUID[]::new),
                s.encode(evidence),
                signed,
                content == null ? null : content.toString());
        s.log(actor, id, action, Map.of("version", version + 1, "status", next, "operation", key));
        var no = db.queryForObject("select doc_no from hazard.hazard where id=?", String.class, id);
        if (!"rate-act".equals(action))
            db.query(
                    "select source_branch,occurrence_id from hazard.hazard where id=? and source_branch is not null",
                    q -> {
                        origins.progress(
                                q.getObject(1, UUID.class),
                                q.getObject(2, UUID.class),
                                id,
                                no,
                                version + 1,
                                next,
                                at);
                    },
                    id);
        var event =
                switch (action) {
                    case "confirm-major" -> "hazard.hazard.major-confirmed";
                    case "rate-act" -> "hazard.act.rated";
                    case "accept", "evaluate-pass" -> "hazard.hazard.closed";
                    case "accept-fail", "evaluate-fail" -> "hazard.hazard.returned";
                    case "complete", "work-return" ->
                            next.equals("PENDING_RECTIFY")
                                    ? "hazard.hazard.returned"
                                    : "hazard.hazard.pending-accept";
                    case "reject-major" -> "hazard.hazard.rejected";
                    case "reassign", "approval", "downgrade" -> "hazard.hazard.verified";
                    default -> null;
                };
        if (HazardMilestone.MAJOR.equals(event) || HazardMilestone.CLOSED.equals(event))
            events.publishEvent(new HazardMilestone(event, id, version + 1, at));
        if (event != null)
            s.notify.publishEvent(
                    new NotifyEventCommand(
                            s.ids.newId(),
                            event,
                            Map.of(
                                    "ownerOrgId",
                                    db.queryForObject(
                                            "select owner_org_id from hazard.hazard where id=?",
                                            UUID.class,
                                            id)),
                            DOC,
                            id));
        return new HazardReceipt(id, no, next, version + 1);
    }

    @org.springframework.modulith.events.ApplicationModuleListener(
            condition =
                    ApprovalDelivery.REPLAY_OR
                            + "#p0.docType() == 'HAZARD' and #p0.gateCode() == 'APPROVAL'")
    public void approved(ApprovalCompleted e) {
        if (!DOC.equals(e.docType()) || !"APPROVAL".equals(e.gateCode()) || e.result() == null)
            return;
        var versions =
                db.queryForList(
                        """
            select version from hazard.hazard where id=? and approval_id=? and status='PLAN_APPROVAL'
              and major and approval_version is not null and approval_version<=version
              and not exists(select 1 from hazard.intake_action a where a.hazard_id=hazard.hazard.id
                and a.doc_version>hazard.hazard.approval_version and a.action<>'rate-act') for update
            """,
                        Integer.class,
                        e.docId(),
                        e.instanceId());
        if (versions.isEmpty()) return;
        var proof = proofs.prove(e).orElseThrow(HazardAccess::changed);
        proof.verify();
        boolean pass = e.result() == ApprovalResult.APPROVED;
        db.update("update hazard.hazard set supervised=? where id=?", pass, e.docId());
        advance(
                e.docId(),
                versions.getFirst(),
                pass ? "PENDING_RECTIFY" : "PENDING_PLAN",
                "approval",
                null,
                null,
                proof.completionId(),
                s.hash("approval", e),
                e.lastOpinion(),
                List.of(),
                e,
                null,
                null);
        proof.verify();
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void backlogCancelled(HazardBacklogApi.Cancelled e) {
        if (!backlog.proven(e)) throw changed();
        var versions =
                db.queryForList(
                        """
            select version from hazard.hazard where id=? and target_type='PM_BACKLOG'
              and target_id=? and target_version<? and status='RECTIFYING' for update
            """,
                        Integer.class,
                        e.hazard(),
                        e.item(),
                        e.version());
        if (versions.isEmpty()) return;
        reset(e.hazard());
        advance(
                e.hazard(),
                versions.getFirst(),
                "PENDING_RECTIFY",
                "work-return",
                null,
                null,
                s.ids.newId(),
                s.hash("backlog-cancel", e),
                "停机待办已取消",
                List.of(),
                e,
                null,
                null);
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void progressOfOrder(RectificationApi.Transition e) {
        if (!orders.proven(e)) return;
        db.query(
                """
            select version,target_id,target_version,major from hazard.hazard where id=? and target_type='WO'
                and target_id=? and status='RECTIFYING' for update
            """,
                q -> {
                    if ("CONVERTED".equals(e.state())
                            && orders.convertedToProject(e.order(), e.version())) return;
                    var next =
                            progress(
                                    q.getObject(2, UUID.class),
                                    e.order(),
                                    q.getInt(3),
                                    e.version(),
                                    e.state(),
                                    q.getBoolean(4));
                    if (next == null) return;
                    if (next.equals("PENDING_RECTIFY")) reset(e.source());
                    else
                        db.update(
                                "update hazard.hazard set finished_at=?,target_version=? where id=?",
                                e.at(),
                                e.version(),
                                e.source());
                    advance(
                            e.source(),
                            q.getInt(1),
                            next,
                            "work-return",
                            null,
                            null,
                            s.ids.newId(),
                            s.hash("work", e),
                            e.state(),
                            List.of(),
                            Map.of("state", e.state(), "version", e.version()),
                            null,
                            null);
                },
                e.source(),
                e.order());
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void fulfilled(com.plant.eam.lifecycle.spi.ProjectTransfer.Fulfilled event) {
        if (!projects.getObject().proven(event)) throw changed();
        boolean direct = DOC.equals(event.type());
        var type = direct ? "PROJECT" : event.type();
        UUID target = direct ? event.project() : event.source();
        db.query(
                """
            select id,version,major from hazard.hazard where target_type=? and target_id=? and status='RECTIFYING'
                and equipment_id=? for update
            """,
                q -> {
                    var id = q.getObject(1, UUID.class);
                    if (direct && !id.equals(event.source())) throw changed();
                    db.update("update hazard.hazard set finished_at=? where id=?", event.at(), id);
                    advance(
                            id,
                            q.getInt(2),
                            pending(q.getBoolean(3)),
                            "work-return",
                            null,
                            null,
                            s.ids.newId(),
                            s.hash("project", event),
                            "项目分项已执行并验收",
                            List.of(),
                            Map.of("result", "EXECUTED", "at", event.at()),
                            null,
                            null);
                },
                type,
                target,
                event.equipment());
    }
}

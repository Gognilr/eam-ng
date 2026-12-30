package com.plant.eam.moc.app;

import static com.plant.eam.moc.app.MocStore.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.moc.api.*;
import com.plant.eam.moc.api.MocModel.*;
import com.plant.eam.moc.domain.MocRules;
import com.plant.eam.moc.spi.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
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
public class ChangeManagement implements MocApi {
    private static final int TITLE_LENGTH = 180;

    private final MocStore s;
    private final JdbcTemplate db;
    private final Ids ids;
    private final AssetReferenceLockApi assets;
    private final DictionaryApi dictionary;
    private final OrgQueryApi org;
    private final DataScopeChecker scope;
    private final NumberingApi numbers;
    private final RuleEngine rules;
    private final ApprovalCompletionProofApi proofs;
    private final ObjectProvider<MocOrigin> origins;
    private final ObjectProvider<ImplementationSource> links;
    private final ObjectProvider<EquipmentBusinessWriteApi> ledger;
    private final ObjectMapper json;

    public ChangeManagement(
            MocStore s,
            JdbcTemplate db,
            Ids ids,
            AssetReferenceLockApi assets,
            DictionaryApi dictionary,
            OrgQueryApi org,
            DataScopeChecker scope,
            NumberingApi numbers,
            RuleEngine rules,
            ApprovalCompletionProofApi proofs,
            ObjectProvider<MocOrigin> origins,
            ObjectProvider<ImplementationSource> links,
            ObjectProvider<EquipmentBusinessWriteApi> ledger,
            ObjectMapper json) {
        this.s = s;
        this.db = db;
        this.ids = ids;
        this.assets = assets;
        this.dictionary = dictionary;
        this.org = org;
        this.scope = scope;
        this.numbers = numbers;
        this.rules = rules;
        this.proofs = proofs;
        this.origins = origins;
        this.links = links;
        this.ledger = ledger;
        this.json = json;
    }

    private static final String APPLY = "moc:apply",
            MANAGE = "moc:manage",
            ASSESS = "moc:assess",
            VERIFY = "moc:verify";
    private static final Set<String> TASKS =
            Set.of(
                    "DRAWING_UPDATE",
                    "PROCEDURE_UPDATE",
                    "TRAINING",
                    "EQUIPMENT_CHANGE",
                    "INTERLOCK_UPDATE",
                    "OTHER");

    public MocBoard board() {
        var rows = s.list().stream().filter(this::visible).toList();
        var a = new ArrayList<String>();
        if (s.has(APPLY)) a.add("create");
        if (s.has("config:edit")) a.add("template");
        var types = new LinkedHashMap<String, String>();
        dictionary.all().stream()
                .filter(t -> "MOC_TYPE".equals(t.code()))
                .flatMap(t -> t.items().stream())
                .filter(DictionaryItemView::enabled)
                .forEach(i -> types.put(i.code(), i.name()));
        return new MocBoard(rows, templates(), types, a);
    }

    private boolean visible(MocFile f) {
        if (f.equipment != null && !s.hasExternal("asset:equipment:view")
                || f.location != null && !s.hasExternal("asset:location:view")) return false;
        if (("PROJECT".equals(f.sourceType) || "PRJ_CHANGE".equals(f.sourceType))
                && !s.hasExternal("project:project:view")) return false;
        if ("INTERLOCK".equals(f.sourceType) && !s.hasExternal("specialty:interlock:view"))
            return false;
        return f.affected.stream()
                        .allMatch(
                                a ->
                                        scope.canRead(objectType(a.kind()), a.id())
                                                && (!"EQUIPMENT".equals(a.kind())
                                                        || s.hasExternal("asset:equipment:view"))
                                                && (!"LOCATION".equals(a.kind())
                                                        || s.hasExternal("asset:location:view")))
                && f.tasks.stream()
                        .allMatch(
                                t ->
                                        t.linkId() == null
                                                || scope.canRead(t.linkType(), t.linkId())
                                                        && s.hasExternal(
                                                                "WO".equals(t.linkType())
                                                                        ? "maint:wo:view"
                                                                        : "project:project:view"));
    }

    private String objectType(String kind) {
        return "LOCATION".equals(kind) ? "ASSET_LOCATION" : kind;
    }

    private List<MocTemplate> templates() {
        return db.query(
                "select code,version,items from moc.template order by code",
                (r, n) ->
                        new MocTemplate(
                                r.getString(1),
                                r.getInt(2),
                                List.of(json.readValue(r.getString(3), String[].class))));
    }

    public MocBoard template(MocTemplate input) {
        var actor = s.require("config:edit");
        check(
                text(input.code()).matches("[A-Z][A-Z0-9_]{0,63}")
                        && input.items() != null
                        && !input.items().isEmpty()
                        && input.items().stream().map(MocStore::text).distinct().count()
                                == input.items().size());
        UUID key =
                input.version() < 0
                        ? db.queryForObject(
                                "insert into moc.template(created_at,created_by,updated_at,updated_by,code,items) values(?,?,?,?,?,?::jsonb) returning id",
                                UUID.class,
                                s.now(),
                                actor.id(),
                                s.now(),
                                actor.id(),
                                input.code(),
                                s.encode(input.items()))
                        : db
                                .query(
                                        "update moc.template set updated_at=?,updated_by=?,version=version+1,items=?::jsonb where code=? and version=? returning id",
                                        (r, n) -> r.getObject(1, UUID.class),
                                        s.now(),
                                        actor.id(),
                                        s.encode(input.items()),
                                        input.code(),
                                        input.version())
                                .stream()
                                .findFirst()
                                .orElseThrow(MocStore::conflict);
        s.trace(key, "template", actor.id());
        return board();
    }

    private void fill(MocFile f, MocDraft d) {
        check(
                d != null
                        && !d.sameKind()
                        && (d.equipment() != null || d.location() != null)
                        && text(d.title()).length() <= TITLE_LENGTH);
        dictionary.requireEnabledForReference("MOC_TYPE", text(d.type()));
        check(
                d.temporary()
                        ? d.expireOn() != null && d.expireOn().isAfter(s.today())
                        : d.expireOn() == null);
        f.equipment = d.equipment();
        f.location = d.location();
        f.title = text(d.title());
        f.type = d.type();
        f.reason = text(d.reason());
        f.content = text(d.content());
        f.temporary = d.temporary();
        f.expireOn = d.expireOn();
        f.affectsSis = d.affectsSis();
        f.emergency = d.emergency();
        f.affected = new ArrayList<>(d.affected() == null ? List.of() : d.affected());
        for (var a : f.affected) {
            check(
                    a != null
                            && a.id() != null
                            && Set.of(
                                            "LOCATION",
                                            "EQUIPMENT",
                                            "INTERLOCK",
                                            "PROCEDURE",
                                            "DOCUMENT",
                                            "DRAWING")
                                    .contains(text(a.kind())));
            text(a.description());
        }
    }

    private int objects(MocFile f) {
        var units = new HashSet<UUID>();
        f.special = false;
        if (f.location != null) {
            scope.requireWrite("ASSET_LOCATION", f.location);
            var l = assets.lockLocation(f.location);
            expect(f.owner.equals(l.effectiveOwnerOrgId()));
            if (l.unitId() != null) units.add(l.unitId());
        }
        for (var id : MocHistory.devices(f)) {
            scope.requireWrite("EQUIPMENT", id);
            var e = assets.lockEquipment(id);
            f.special |= e.specialEquipment();
            if (id.equals(f.equipment))
                expect(
                        e.ownerOrgId().equals(f.owner)
                                && Objects.equals(f.specialty, e.specialtyCode())
                                && Objects.equals(f.domain, e.domainCode())
                                && (f.location == null || f.location.equals(e.locationId())));
            if (e.unitId() != null) units.add(e.unitId());
        }
        for (var a : f.affected) {
            scope.requireRead(objectType(a.kind()), a.id());
            if (a.kind().equals("LOCATION")) {
                var unit = assets.lockLocation(a.id()).unitId();
                if (unit != null) units.add(unit);
            }
        }
        return units.size();
    }

    private MocFile draft(MocDraft d) {
        var f = new MocFile();
        fill(f, d);
        f.id = ids.newId();
        f.status = "DRAFT";
        f.number = numbers.next(DOC, Map.of());
        return f;
    }

    public MocView create(UUID op, MocDraft d) {
        var actor = s.require(APPLY);
        UUID existing = s.replay(op, null, "create", d);
        if (existing != null) return view(existing);
        var f = draft(d);
        f.applicant = actor.id();
        if (f.equipment != null) {
            var e = assets.lockEquipment(f.equipment);
            f.owner = e.ownerOrgId();
            f.domain = e.domainCode();
            f.specialty = e.specialtyCode();
        } else f.owner = assets.lockLocation(f.location).effectiveOwnerOrgId();
        expect(f.owner != null);
        objects(f);
        s.save(f, "create", op, d, actor);
        return view(f.id);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID createFromSource(CreateMocCmd cmd) {
        var source =
                origins.stream()
                        .filter(x -> x.type().equals(cmd.source()))
                        .findFirst()
                        .orElseThrow(MocStore::hidden);
        var ref = source.lock(cmd.id(), cmd.version());
        var prior =
                db.queryForList(
                        "select id from moc.moc where source_type=? and source_id=? and source_version=?",
                        UUID.class,
                        cmd.source(),
                        cmd.id(),
                        cmd.version());
        if (!prior.isEmpty()) return prior.getFirst();
        var f = draft(ref.draft());
        f.owner = ref.owner();
        f.domain = ref.domain();
        f.specialty = ref.specialty();
        f.applicant = ref.author();
        f.sourceType = cmd.source();
        f.sourceId = cmd.id();
        f.sourceVersion = cmd.version();
        s.save(f, "from-source", ids.newId(), cmd, null);
        return f.id;
    }

    public MocStatus status(UUID id, CreateMocCmd origin, UUID object) {
        var f = s.get(id, false);
        if (origin == null
                || f.sourceId == null
                || f.sourceVersion == null
                || !origin.equals(new CreateMocCmd(f.sourceType, f.sourceId, f.sourceVersion))
                || !visible(f)
                || object == null
                || "INTERLOCK".equals(f.sourceType)
                        && f.affected.stream()
                                .noneMatch(
                                        a -> "INTERLOCK".equals(a.kind()) && object.equals(a.id()))
                || !(object.equals(f.equipment)
                        || object.equals(f.location)
                        || f.affected.stream().anyMatch(a -> object.equals(a.id()))))
            throw hidden();
        return new MocStatus(
                f.id,
                f.version,
                f.status,
                f.level,
                MocRules.permits(
                        f.status,
                        f.approved && !f.restored,
                        f.expireOn,
                        s.today(),
                        origin.id(),
                        f.sourceId),
                "CLOSED".equals(f.status),
                f.number);
    }

    private ImplementationSource link(String type) {
        return links.stream()
                .filter(l -> l.type().equals(type))
                .findFirst()
                .orElseThrow(MocStore::hidden);
    }

    private void addTask(MocFile f, MocTask t) {
        check(
                t != null
                        && TASKS.contains(text(t.kind()))
                        && t.owner() != null
                        && "ACTIVE".equals(org.person(t.owner()).status()));
        check((t.linkType() == null) == (t.linkId() == null));
        if (t.linkId() != null) {
            check(Set.of("PROJECT", "WO").contains(t.linkType()));
            scope.requireRead(t.linkType(), t.linkId());
            var ref = link(t.linkType()).lock(t.linkId(), true);
            expect(
                    ref.closedAt() == null
                            && (ref.equipment() != null
                                    ? MocHistory.devices(f).contains(ref.equipment())
                                    : f.location != null && f.location.equals(ref.location())));
            expect(f.tasks.stream().noneMatch(a -> t.linkId().equals(a.linkId())));
        }
        f.tasks.add(
                new MocTask(
                        ids.newId(),
                        t.kind(),
                        text(t.content()),
                        t.owner(),
                        t.due(),
                        t.linkType(),
                        t.linkId(),
                        null,
                        null));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void completed(String type, UUID id) {
        var original = link(type).lock(id, false);
        if (original.closedAt() == null) return;
        for (UUID key :
                db.queryForList(
                        "select id from moc.moc where payload->'tasks' @> ?::jsonb order by id for update",
                        UUID.class,
                        s.encode(List.of(Map.of("linkType", type, "linkId", id))))) {
            var f = s.raw(key, true);
            if (f.tasks.stream()
                    .noneMatch(
                            t ->
                                    id.equals(t.linkId())
                                            && type.equals(t.linkType())
                                            && t.doneAt() == null)) continue;
            f.tasks.replaceAll(
                    t ->
                            id.equals(t.linkId()) && type.equals(t.linkType()) && t.doneAt() == null
                                    ? done(t, "关联单据已关闭", original.closedAt())
                                    : t);
            s.save(f, "linked-closed", ids.newId(), Map.of("original", id), null);
        }
    }

    private MocTask done(MocTask t, String note, OffsetDateTime at) {
        return new MocTask(
                t.id(),
                t.kind(),
                t.content(),
                t.owner(),
                t.due(),
                t.linkType(),
                t.linkId(),
                note,
                at);
    }

    private boolean allDone(MocFile f) {
        return !f.tasks.isEmpty()
                && f.tasks.stream()
                        .allMatch(
                                t ->
                                        MocRules.complete(
                                                t.linkType(),
                                                t.doneAt() != null,
                                                t.doneAt() != null));
    }

    private boolean expired(MocFile f) {
        return f.temporary && !f.restored && s.today().isAfter(f.expireOn);
    }

    private List<String> actions(MocFile f) {
        var a = new ArrayList<String>();
        if (!s.writable(f) || !visible(f)) return a;
        boolean own = f.applicant.equals(s.actor().id()) && s.has(APPLY);
        if (own && Set.of("DRAFT", "ASSESSING").contains(f.status)) a.add("cancel");
        if (f.status.equals("DRAFT") && s.has(APPLY)) a.addAll(List.of("edit", "submit"));
        if (f.status.equals("ASSESSING")
                || f.emergency
                        && !f.approved
                        && f.status.equals("IMPLEMENTING")
                        && f.approval == null) if (s.has(ASSESS)) a.add("assessed");
        if (f.status.equals("IMPLEMENTING") && !expired(f)) {
            if (s.has(MANAGE)) {
                a.add("task");
                if (f.tasks.stream()
                        .anyMatch(
                                t ->
                                        t.doneAt() == null
                                                && t.linkId() == null
                                                && t.owner().equals(s.actor().personId())))
                    a.add("done");
                if (f.approved && allDone(f)) a.add("to-verify");
            }
        }
        if (f.status.equals("VERIFYING") && !expired(f) && s.has(VERIFY))
            a.addAll(List.of("verify", "close"));
        if (f.status.equals("EXPIRED_PENDING") && !f.restored) {
            if (s.has(MANAGE)) a.add("restore-done");
            if (s.has(APPLY) && f.approval == null && !f.risks.isEmpty()) a.add("extend");
        }
        return a;
    }

    public MocView view(UUID id) {
        var f = s.get(id, false);
        if (!visible(f)) throw hidden();
        return new MocView(f, actions(f), s.history(id));
    }

    private void submit(MocFile f) {
        check(!expired(f));
        int units = objects(f);
        var pin = rules.pin(List.of("MOC_LEVEL", "MOC_FLOW"));
        f.levelPin = pin.get("MOC_LEVEL");
        f.flowPin = pin.get("MOC_FLOW");
        expect(f.levelPin != null && f.flowPin != null);
        var out =
                rules.evaluateAndLog(
                                "MOC_LEVEL",
                                f.levelPin,
                                new Facts(
                                        Map.of(
                                                "moc.type",
                                                f.type,
                                                "moc.affectsSis",
                                                f.affectsSis,
                                                "moc.affectsSpecialEquipment",
                                                f.special,
                                                "moc.temporary",
                                                f.temporary,
                                                "moc.affectedUnitCount",
                                                units,
                                                "moc.source",
                                                Objects.toString(f.sourceType, "MANUAL"))),
                                DOC,
                                f.id)
                        .outputs();
        f.level = text((String) out.get("level"));
        f.method = text((String) out.get("assessMethod"));
        expect(
                out.get("needsPssr") instanceof Boolean
                        && out.get("allowEmergency") instanceof Boolean);
        f.pssr = Boolean.TRUE.equals(out.get("needsPssr"));
        f.status = "ASSESSING";
        if (f.emergency && Boolean.TRUE.equals(out.get("allowEmergency"))) {
            expect(out.get("emergencyHours") instanceof Number n && n.intValue() > 0);
            f.deadline = s.now().plusHours(((Number) out.get("emergencyHours")).longValue());
            f.status = "IMPLEMENTING";
        }
    }

    private void approval(MocFile f, UUID by) {
        var facts = new HashMap<String, Object>();
        facts.put("ownerOrgId", f.owner);
        facts.put("moc.type", f.type);
        facts.put("moc.level", f.level);
        if (f.specialty != null) facts.put("equipment.specialtyCode", f.specialty);
        f.approval =
                s.start(DOC, f.id, f.number, f.title, "APPROVAL", "MOC_FLOW", f.flowPin, facts, by);
        if (f.deadline == null || f.extension != null) f.status = "APPROVING";
    }

    public MocView act(UUID id, String action, UUID op, MocCommand c) {
        var f = s.get(id, true);
        var actor = s.actor();
        var permission =
                switch (action) {
                    case "assessed" -> ASSESS;
                    case "verify", "close" -> VERIFY;
                    case "task", "done", "to-verify", "restore-done" -> MANAGE;
                    default -> APPLY;
                };
        s.require(permission);
        if (s.replay(op, id, action, c) != null) return view(id);
        expect(f.version == c.version() && actions(f).contains(action));
        switch (action) {
            case "cancel" -> f.status = "CANCELLED";
            case "edit" -> {
                var d = c.draft();
                check(
                        d != null
                                && Objects.equals(f.equipment, d.equipment())
                                && Objects.equals(f.location, d.location()));
                if ("INTERLOCK".equals(f.sourceType))
                    expect(
                            f.content.equals(d.content())
                                    && f.reason.equals(d.reason())
                                    && f.title.equals(d.title())
                                    && !d.temporary()
                                    && !d.emergency()
                                    && f.affectsSis == d.affectsSis());
                if (f.sourceId != null)
                    expect(
                            f.type.equals(d.type())
                                    && (!f.affectsSis || d.affectsSis())
                                    && d.affected() != null
                                    && d.affected().containsAll(f.affected));
                fill(f, d);
                objects(f);
            }
            case "submit" -> submit(f);
            case "assessed" -> {
                check(c.risks() != null && !c.risks().isEmpty());
                for (var risk : c.risks()) {
                    text(risk.hazard());
                    text(risk.measure());
                }
                f.risks = c.risks();
                f.conclusion = text(c.note());
                approval(f, actor.id());
            }
            case "task" -> addTask(f, c.task());
            case "done" -> {
                var t =
                        f.tasks.stream()
                                .filter(
                                        x ->
                                                x.id().equals(c.taskId())
                                                        && x.linkId() == null
                                                        && x.doneAt() == null
                                                        && x.owner().equals(actor.personId()))
                                .findFirst()
                                .orElseThrow(MocStore::hidden);
                f.tasks.set(f.tasks.indexOf(t), done(t, text(c.note()), s.now()));
            }
            case "to-verify" -> {
                var items = new LinkedHashSet<String>();
                if (c.template() != null)
                    items.addAll(
                            templates().stream()
                                    .filter(t -> t.code().equals(c.template()))
                                    .findFirst()
                                    .orElseThrow(MocStore::hidden)
                                    .items());
                items.add("相关文件已更新");
                items.add("人员培训已完成");
                if (f.pssr) items.add("开车前安全审查已通过");
                f.checklist = List.copyOf(items);
                f.status = "VERIFYING";
            }
            case "verify", "close" -> {
                check(
                        c.checks() != null
                                && f.checklist.equals(
                                        c.checks().stream().map(CheckResult::item).toList()));
                for (var item : c.checks()) {
                    check(Set.of("OK", "NA", "ISSUE").contains(text(item.result())));
                    text(item.note());
                    if (action.equals("close")) expect("OK".equals(item.result()));
                }
                f.verification = c.checks();
                if (action.equals("close")) {
                    expect(f.approved && allDone(f));
                    f.status = "CLOSED";
                }
            }
            case "extend" -> {
                check(c.extension() != null && c.extension().isAfter(s.today()));
                f.extension = c.extension();
                f.reason = text(c.note());
                approval(f, actor.id());
            }
            case "restore-done" -> {
                MocRules.restore(f.status, c.note());
                expect(f.tasks.stream().noneMatch(t -> t.linkId() != null && t.doneAt() == null));
                f.tasks.add(
                        new MocTask(
                                ids.newId(),
                                "RESTORE",
                                "恢复原状",
                                actor.personId(),
                                f.expireOn,
                                null,
                                null,
                                c.note(),
                                s.now()));
                f.status = "CLOSED";
                f.restored = true;
            }
            default -> throw denied();
        }
        UUID revision = s.save(f, action, op, c, actor);
        if ("CLOSED".equals(f.status)) {
            var at =
                    db.queryForObject(
                            "select created_at from moc.revision where id=?",
                            OffsetDateTime.class,
                            revision);
            for (var equipment : MocHistory.devices(f))
                ledger.getObject().recordEvent(MocHistory.event(f, equipment, revision, at));
            s.notice(f, "moc.moc.closed");
        }
        return view(id);
    }

    @org.springframework.modulith.events.ApplicationModuleListener(
            condition =
                    ApprovalDelivery.REPLAY_OR
                            + "#p0.docType() == 'MOC' and #p0.gateCode() == 'APPROVAL'")
    public void decision(ApprovalCompleted e) {
        if (!DOC.equals(e.docType()) || !"APPROVAL".equals(e.gateCode())) return;
        var f = s.raw(e.docId(), true);
        if (f.approval == null || !f.approval.equals(e.instanceId())) return;
        var proof = proofs.prove(e).orElseThrow(MocStore::conflict);
        proof.verify();
        f.lastApproval = f.approval;
        f.approval = null;
        f.opinion = e.lastOpinion();
        f.approved = e.result() == ApprovalResult.APPROVED;
        if (f.restored) {
            f.approved = false;
            f.status = "CLOSED";
        } else if (f.approved) {
            if (f.extension != null) {
                f.expireOn = f.extension;
                f.extension = null;
                f.expired = null;
                f.verification = List.of();
            }
            f.status = expired(f) ? "EXPIRED_PENDING" : "IMPLEMENTING";
            if (!expired(f)) s.notice(f, "moc.moc.approved");
        } else {
            f.status =
                    f.extension != null || f.expired != null
                            ? "EXPIRED_PENDING"
                            : e.result() == ApprovalResult.REJECTED ? "REJECTED" : "ASSESSING";
            f.extension = null;
        }
        s.save(f, "approval", proof.completionId(), e, null);
        proof.verify();
    }

    public void deadlines() {
        for (UUID id :
                db.queryForList(
                        "select id from moc.moc where status in ('IMPLEMENTING','VERIFYING','CLOSED') and payload->>'temporary'='true' order by id",
                        UUID.class)) {
            var f = s.raw(id, true);
            if (f.restored
                    || s.today().equals(f.reminded)
                    || !Set.of("IMPLEMENTING", "VERIFYING", "CLOSED").contains(f.status)) continue;
            String event = null;
            if (expired(f)) {
                event = "temporary-expired";
                f.status = "EXPIRED_PENDING";
                f.expired = s.today();
            }
            // 本轮和下次日检之间到期，及到期当天。
            else if (!s.today().plusDays(1).isBefore(f.expireOn)) event = "temporary-expiring";
            if (event != null) {
                f.reminded = s.today();
                s.save(f, event, ids.newId(), Map.of("day", s.today()), null);
                s.notice(f, "moc.moc." + event);
            }
        }
    }

    public void overdue() {
        for (UUID id :
                db.queryForList(
                        "select id from moc.moc where status in ('IMPLEMENTING','EXPIRED_PENDING') and payload->>'deadline' is not null order by id",
                        UUID.class)) {
            var f = s.raw(id, true);
            if (f.restored
                    || f.approved
                    || f.deadline == null
                    || !s.now().isAfter(f.deadline)
                    || !Set.of("IMPLEMENTING", "EXPIRED_PENDING").contains(f.status)) continue;
            if (!db.queryForList(
                            "select id from moc.revision where doc_id=? and action='emergency-overdue' and request->>'day'=?",
                            UUID.class,
                            id,
                            s.today().toString())
                    .isEmpty()) continue;
            s.save(f, "emergency-overdue", ids.newId(), Map.of("day", s.today()), null);
            s.notice(f, "moc.moc.emergency-overdue");
        }
    }
}

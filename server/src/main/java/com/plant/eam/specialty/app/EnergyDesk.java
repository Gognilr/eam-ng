package com.plant.eam.specialty.app;

import static com.plant.eam.specialty.app.ComplianceStore.*;
import static com.plant.eam.specialty.domain.EnergySequence.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.maint.api.WorkSiteApi;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.spi.*;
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
public class EnergyDesk implements EnergyApi, InterlockServiceHistory {
    private final JdbcTemplate db;
    private final ComplianceStore store;
    private final ProfessionalStore professional;
    private final WorkSiteApi orders;
    private final SiteEvidenceApi site;
    private final EnergySigning signing;
    private final DataScopeChecker scope;
    private final UserScopeApi scopes;
    private final EquipmentApi assets;
    private final QualificationApi qualifications;
    private final AuditApi audit;
    private final ObjectMapper json;
    private final Ids ids;
    private final ParamApi params;
    private final ObjectProvider<RecoveryGate> recover;
    private final NotifyApi notify;
    private final org.springframework.context.ApplicationEventPublisher events;

    public EnergyDesk(
            JdbcTemplate db,
            ComplianceStore store,
            ProfessionalStore professional,
            WorkSiteApi orders,
            SiteEvidenceApi site,
            EnergySigning signing,
            DataScopeChecker scope,
            UserScopeApi scopes,
            EquipmentApi assets,
            QualificationApi qualifications,
            AuditApi audit,
            ObjectMapper json,
            Ids ids,
            ParamApi params,
            ObjectProvider<RecoveryGate> recover,
            NotifyApi notify,
            org.springframework.context.ApplicationEventPublisher events) {
        this.db = db;
        this.store = store;
        this.professional = professional;
        this.orders = orders;
        this.site = site;
        this.signing = signing;
        this.scope = scope;
        this.scopes = scopes;
        this.assets = assets;
        this.qualifications = qualifications;
        this.audit = audit;
        this.json = json;
        this.ids = ids;
        this.params = params;
        this.recover = recover;
        this.notify = notify;
        this.events = events;
    }

    public void serialize() {
        db.query("select pg_advisory_xact_lock(hashtextextended('energy/isolation',0))", r -> {});
    }

    private CurrentUser user(String right) {
        var u = store.actor();
        if (!store.has(u.id(), "energy:view") || !store.has(u.id(), "energy:" + right))
            throw denied();
        return u;
    }

    private String encode(Object value) {
        return json.writeValueAsString(value);
    }

    private Instant now() {
        return store.now().toInstant();
    }

    private EnergyFile load(UUID id, boolean write) {
        user(write ? "act" : "view");
        scope.requireRead("ENERGY", id);
        if (write) scope.requireWrite("ENERGY", id);
        var f =
                db
                        .query(
                                write
                                        ? "select payload from specialty.energy where id=? for update"
                                        : "select payload from specialty.energy where id=? for share",
                                (r, n) -> json.readValue(r.getString(1), EnergyFile.class),
                                id)
                        .stream()
                        .findFirst()
                        .orElseThrow(ComplianceStore::missing);
        scope.requireRead("WO", f.plan.order());
        scope.requireRead("EQUIPMENT", f.equipment);
        scope.requireRead("ASSET_LOCATION", f.location);
        if (f.plan.origin() != null) scope.requireRead("PROFESSIONAL", f.plan.origin());
        return f;
    }

    public Optional<EnergyFile> visible(UUID id) {
        var u = store.actor();
        if (!store.has(u.id(), "energy:view") || !scope.canRead("ENERGY", id))
            return Optional.empty();
        return db
                .query(
                        "select payload from specialty.energy where id=? for share",
                        (r, n) -> json.readValue(r.getString(1), EnergyFile.class),
                        id)
                .stream()
                .filter(
                        v ->
                                scope.canRead("WO", v.plan.order())
                                        && scope.canRead("EQUIPMENT", v.equipment)
                                        && scope.canRead("ASSET_LOCATION", v.location)
                                        && (v.plan.origin() == null
                                                || scope.canRead("PROFESSIONAL", v.plan.origin())))
                .findFirst();
    }

    public EnergyFile original(UUID id) {
        var f = load(id, false);
        expect(f.log.stream().allMatch(a -> signing.verified(a.signature(), a.user(), null)));
        return f;
    }

    public List<EnergyFile> forOrder(UUID order) {
        scope.requireRead("WO", order);
        return db
                .queryForList(
                        "select id from specialty.energy where order_id=? order by id",
                        UUID.class,
                        order)
                .stream()
                .map(this::original)
                .toList();
    }

    private UUID replay(UUID op, String action, Object value) {
        var u = store.actor();
        return db
                .query(
                        """
            select doc_id,action=? and actor=? and device is not distinct from cast(? as uuid) and request=?::jsonb
            from specialty.energy_entry where operation=?
            """,
                        (r, n) -> {
                            expect(r.getBoolean(2));
                            return r.getObject(1, UUID.class);
                        },
                        action,
                        u.id(),
                        u.deviceId(),
                        encode(value),
                        op)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private void record(
            EnergyFile f, String action, UUID op, Object value, JsonNode snapshot, UUID signature) {
        var u = store.actor();
        db.update(
                """
            insert into specialty.energy_entry(doc_id,version,operation,actor,device,action,request,snapshot,signature_id,recorded_at)
            values(?,?,?,?,?,?,?::jsonb,?::jsonb,?,?)
            """,
                f.id,
                f.version,
                op,
                u.id(),
                u.deviceId(),
                action,
                encode(value),
                encode(snapshot),
                signature,
                store.now());
        if (signature != null) expect(signing.verified(signature, u.id(), null));
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "specialty.energy." + action,
                                "specialty",
                                "ENERGY",
                                f.id,
                                u.id(),
                                null,
                                "专业单据办理",
                                Map.of("version", f.version)))
                == null) throw denied();
    }

    private record Policy(Map<String, List<String>> interlock, Map<String, String> electric) {}

    private Policy policy() {
        return json.readValue(params.requiredValue("specialty.energy"), Policy.class);
    }

    public EnergyView create(EnergyCreate c) {
        var u = user("apply");
        var p = c.plan();
        require(
                c.operation() != null
                        && p != null
                        && p.order() != null
                        && text(p.point())
                        && text(p.circuit())
                        && text(p.selector())
                        && text(p.instruction())
                        && text(p.impact())
                        && text(p.grade())
                        && p.due() != null
                        && p.steps() != null
                        && Set.of("POWER", "INTERLOCK", "WORK", "SWITCH", "VALVE", "TEMP")
                                .contains(p.kind()));
        var work = orders.lock(p.order());
        serialize();
        var old = replay(c.operation(), "create", c);
        if (old != null) return detail(old);
        var e = assets.get(work.equipment());
        require(
                p.due().isAfter(now())
                        && e.locationId().equals(work.location())
                        && e.ownerOrgId().equals(work.owner()));
        if (!scopes.scopeOf(u.id(), "ENERGY", true)
                .includesDocument(
                        null,
                        new DocumentScope(
                                Set.of(e.ownerOrgId()),
                                e.specialtyCode(),
                                e.domainCode(),
                                true,
                                true,
                                true),
                        true)) throw missing();
        var f = new EnergyFile();
        f.id = ids.newId();
        f.creator = u.id();
        f.plan = p;
        f.location = work.location();
        f.equipment = e.id();
        f.number = p.kind() + "-" + f.id;
        f.status = "DRAFT";
        if ("INTERLOCK".equals(p.kind())) {
            var source = professional.get(Objects.requireNonNull(p.origin()), false);
            expect(
                    "INTERLOCK".equals(source.plan.kind)
                            && source.plan.equipment.equals(e.id())
                            && !source.pending
                            && source.location.equals(work.location())
                            && p.circuit().equals(source.plan.code)
                            && p.grade().equals(source.plan.grade)
                            && policy().interlock().containsKey(p.grade()));
        } else require(p.origin() == null);
        f.sequence = steps(p.kind(), policy().interlock().get(p.grade()), p.steps());
        db.update(
                """
            insert into specialty.energy(id,created_by,created_at,updated_by,updated_at,owner_org_id,specialty_code,domain_code,
                equipment_id,location_id,order_id,doc_no,status,deadline,circuit,point,origin,kind,payload)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb)
            """,
                f.id,
                u.id(),
                store.now(),
                u.id(),
                store.now(),
                e.ownerOrgId(),
                e.specialtyCode(),
                e.domainCode(),
                e.id(),
                f.location,
                p.order(),
                f.number,
                f.status,
                OffsetDateTime.ofInstant(p.due(), ZONE),
                p.circuit(),
                p.point(),
                p.origin(),
                p.kind(),
                encode(f));
        scope.requireWrite("ENERGY", f.id);
        record(f, "create", c.operation(), c, json.valueToTree(f), null);
        return detail(f.id);
    }

    private List<EnergyStep> passed(EnergyFile f) {
        return f.log.stream()
                .filter(a -> "PASS".equals(a.result().outcome()) && f.sequence.contains(a.action()))
                .toList();
    }

    private boolean can(EnergyFile f, String action) {
        var u = store.actor();
        if (!store.has(u.id(), "energy:act")
                || !scopes.scopeOf(u.id(), "ENERGY", true)
                        .includesDocument(
                                f.id,
                                signing.scopeOf(f.id).orElseThrow(ComplianceStore::missing),
                                true)) return false;
        if (Set.of("request", "confirm", "restore-request", "receipt").contains(action)
                && !u.id().equals(f.creator)) return false;
        if (Set.of(
                                "approve",
                                "impact",
                                "restore-impact",
                                "restore-approve",
                                "issue",
                                "verify",
                                "executive",
                                "process",
                                "owner",
                                "instrument")
                        .contains(action)
                && u.id().equals(f.creator)) return false;
        var previous = passed(f);
        if (previous.stream()
                .anyMatch(
                        a ->
                                a.user().equals(u.id())
                                        && switch (action) {
                                            case "approve" -> a.action().equals("impact");
                                            case "restore-approve" ->
                                                    a.action().equals("restore-impact");
                                            case "permit" -> a.action().equals("issue");
                                            case "verify" ->
                                                    Set.of(
                                                                    "disconnect",
                                                                    "execute",
                                                                    "tag",
                                                                    "test",
                                                                    "confirm")
                                                            .contains(a.action());
                                            case "watch" -> a.action().equals("command");
                                            case "disconnect", "energize" ->
                                                    a.action().equals("approve")
                                                            || a.action().equals("restore-approve");
                                            default ->
                                                    action.startsWith("operate-")
                                                            && a.action().equals("watch");
                                        })) return false;
        var code = policy().electric().get(action);
        return (code == null
                        || qualifications.isValid(u.personId(), code, store.today(), f.location))
                && site.authority(
                                f.equipment,
                                f.location,
                                f.plan.kind() + "." + action,
                                f.plan.grade())
                        .isPresent();
    }

    public EnergyView detail(UUID id) {
        var f = load(id, false);
        var actions = new ArrayList<String>();
        if (!"CLOSED".equals(f.status)) {
            var next = f.sequence.get(passed(f).size());
            if (can(f, next)) actions.add(next);
            if ("WORK".equals(f.plan.kind()) && "IN_FORCE".equals(f.status)) {
                for (var a : List.of("interrupt", "handover", "extend"))
                    if (can(f, a)) actions.add(a);
            }
            if ("INTERRUPTED".equals(f.status)) {
                actions.remove("restore-request");
                if (can(f, "resume")) actions.add("resume");
            }
        }
        return new EnergyView(f, actions, now());
    }

    public List<EnergyView> list() {
        user("view");
        return db
                .queryForList(
                        "select id from specialty.energy order by updated_at desc", UUID.class)
                .stream()
                .filter(v -> scope.canRead("ENERGY", v))
                .map(
                        v -> {
                            try {
                                return detail(v);
                            } catch (BizException e) {
                                if (e.status() == org.springframework.http.HttpStatus.NOT_FOUND)
                                    return null;
                                throw e;
                            }
                        })
                .filter(Objects::nonNull)
                .toList();
    }

    private record ApprovedStep(UUID id, Instant until) {}

    private ApprovedStep checkOriginal(EnergyFile f, String action) {
        var plan = f.plan;
        var proof =
                site.read(f.equipment, f.location, f.id, "ENERGY:" + action)
                        .orElseThrow(ComplianceStore::conflict);
        var facts = proof.facts();
        expect(
                facts.path("version").asInt(-1) == f.version
                        && facts.path("verified").asBoolean(false)
                        && plan.circuit().equals(facts.path("circuit").asText())
                        && plan.point().equals(facts.path("point").asText())
                        && plan.selector().equals(facts.path("selector").asText())
                        && plan.impact().equals(facts.path("impact").asText()));
        if ("POWER".equals(plan.kind())) {
            expect(
                    facts.path("electricalTickets").asBoolean(false)
                            && facts.path("dispatch").asBoolean(false)
                            && facts.path("voltage").asText().equals(plan.grade())
                            && facts.path("supplyMode").isTextual()
                            && text(facts.path("supplyMode").asText())
                            && facts.path("tickets").isArray());
            if (facts.path("tickets").isEmpty())
                expect(facts.path("notApplicable").asBoolean(false));
            for (var ref : facts.path("tickets")) {
                expect(Set.of("WORK", "SWITCH").contains(ref.path("kind").asText()));
                if (ref.path("external").asBoolean(false)) {
                    expect(
                            text(ref.path("original").asText())
                                    && ref.path("verified").asBoolean(false));
                } else {
                    var ticket = original(UUID.fromString(ref.path("id").asText()));
                    expect(
                            ticket.plan.kind().equals(ref.path("kind").asText())
                                    && ticket.equipment.equals(f.equipment)
                                    && ticket.plan.circuit().equals(plan.circuit())
                                    && ticket.plan.order().equals(plan.order())
                                    && ticket.status.equals(ref.path("status").asText())
                                    && Set.of("IN_FORCE", "CLOSED").contains(ticket.status));
                    if (Set.of("disconnect", "test", "tag").contains(action))
                        expect(
                                ticket.status.equals("IN_FORCE")
                                        && now().isBefore(ticket.plan.due()));
                }
            }
        }
        if ("INTERLOCK".equals(plan.kind())) {
            var original = professional.get(plan.origin(), false);
            expect(
                    !original.pending
                            && plan.grade().equals(original.plan.grade)
                            && plan.circuit().equals(original.plan.code)
                            && f.equipment.equals(original.plan.equipment)
                            && f.sequence.equals(
                                    steps(
                                            plan.kind(),
                                            policy().interlock().get(plan.grade()),
                                            plan.steps())));
        }
        if (f.sequence.indexOf(action) >= f.sequence.indexOf("restore-request")) {
            var gate = recover.getIfUnique();
            boolean actual = !action.equals("restore-request") && !action.equals("restore-impact");
            expect(
                    restorable(
                            gate != null && gate.released(f, actual),
                            facts.path("authorized").asBoolean(false),
                            !actual || facts.path("cleared").asBoolean(false)));
        } else expect(now().isBefore(plan.due()));
        var until = plan.due();
        if (action.equals("extend")) {
            expect(
                    "WORK".equals(plan.kind())
                            && facts.path("approvedUntil").isTextual()
                            && facts.path("extensionApproved").asBoolean(false));
            try {
                until = Instant.parse(facts.path("approvedUntil").asText());
            } catch (DateTimeException e) {
                throw conflict();
            }
            expect(until.isAfter(plan.due()) && !until.isAfter(proof.until()));
        }
        return new ApprovedStep(proof.id(), until);
    }

    public EnergyView act(UUID id, String action, EnergyCommand cmd) {
        var u = user("act");
        var input = cmd.input();
        require(
                input != null
                        && input.operation() != null
                        && text(input.note())
                        && Set.of("PASS", "FAIL").contains(input.outcome()));
        scope.requireRead("ENERGY", id);
        var order =
                orders.lock(
                        db.queryForObject(
                                "select order_id from specialty.energy where id=?",
                                UUID.class,
                                id));
        serialize();
        var f = load(id, true);
        var old = replay(input.operation(), action, input);
        if (old != null) {
            expect(old.equals(id));
            return detail(id);
        }
        expect(
                f.version == input.version()
                        && order.equipment().equals(f.equipment)
                        && order.location().equals(f.location)
                        && detail(id).availableActions().contains(action));
        expect(f.log.stream().allMatch(a -> signing.verified(a.signature(), a.user(), null)));
        var authority =
                site.authority(
                                f.equipment,
                                f.location,
                                f.plan.kind() + "." + action,
                                f.plan.grade())
                        .orElseThrow(ComplianceStore::denied);
        boolean success = "PASS".equals(input.outcome());
        ApprovedStep basis = null;
        if (success) {
            basis = checkOriginal(f, action);
            if (action.equals("tag")) require(text(input.lockNo()) && text(input.tagNo()));
            if (Set.of("disconnect", "bypass", "execute").contains(action))
                expect(
                        !Boolean.TRUE.equals(
                                db.queryForObject(
                                        """
                    select exists(select 1 from specialty.energy where id<>? and kind=? and (circuit=? or point=?)
                    and removed_at is not null and restored_at is null)
                    """,
                                        Boolean.class,
                                        id,
                                        f.plan.kind(),
                                        f.plan.circuit(),
                                        f.plan.point())));
        }
        var position =
                site.read(f.equipment, f.location, u.deviceId(), "POSITION")
                        .orElseThrow(ComplianceStore::denied);
        var snapshot =
                signing.prepare(
                        id,
                        "ENERGY_FIELD",
                        List.of(
                                f,
                                action,
                                input,
                                authority.id(),
                                position.id(),
                                basis == null ? "" : basis));
        var signature = signing.employee(id, "ENERGY_FIELD", cmd.pin());
        expect(
                site.authority(
                                f.equipment,
                                f.location,
                                f.plan.kind() + "." + action,
                                f.plan.grade())
                        .filter(a -> authority.id().equals(a.id()))
                        .isPresent());
        expect(
                site.read(f.equipment, f.location, u.deviceId(), "POSITION")
                        .filter(a -> a.id().equals(position.id()))
                        .isPresent());
        if (success) expect(checkOriginal(f, action).equals(basis));
        if (success && "extend".equals(action)) {
            var p = f.plan;
            f.plan =
                    new EnergyPlan(
                            p.order(),
                            p.kind(),
                            p.point(),
                            p.circuit(),
                            p.selector(),
                            p.impact(),
                            p.origin(),
                            p.instruction(),
                            p.steps(),
                            basis.until(),
                            p.grade());
        }
        f.log.add(
                new EnergyStep(
                        action, u.id(), u.personId(), authority.id(), now(), signature, input));
        if (success) {
            if (Set.of("disconnect", "bypass", "execute").contains(action)) f.removed = now();
            if (Set.of("energize", "restore", "end").contains(action)) f.restored = now();
            var idx = passed(f).size();
            f.status =
                    idx == f.sequence.size()
                            ? "CLOSED"
                            : "interrupt".equals(action)
                                    ? "INTERRUPTED"
                                    : idx == f.sequence.indexOf("restore-request")
                                            ? "IN_FORCE"
                                            : idx > f.sequence.indexOf("restore-request")
                                                    ? "RESTORING"
                                                    : "PROCESSING";
        } else f.status = "EXCEPTION";
        f.version++;
        expect(
                db.update(
                                """
            update specialty.energy set payload=?::jsonb,status=?,removed_at=?,restored_at=?,deadline=?,updated_at=?,updated_by=?,version=?
            where id=? and version=?
            """,
                                encode(f),
                                f.status,
                                time(f.removed),
                                time(f.restored),
                                time(f.plan.due()),
                                store.now(),
                                u.id(),
                                f.version,
                                id,
                                input.version())
                        == 1);
        record(f, action, input.operation(), input, snapshot, signature);
        if (!success || "interrupt".equals(action))
            events.publishEvent(new EnergyApi.Interrupted(f.id, now()));
        return detail(id);
    }

    private OffsetDateTime time(Instant t) {
        return t == null ? null : t.atZone(ZONE).toOffsetDateTime();
    }

    public Optional<Evidence> at(UUID circuit, OffsetDateTime at) {
        var src = professional.get(circuit, false);
        var basis = site.read(src.plan.equipment, src.location, circuit, "COMMISSION").orElse(null);
        if (basis == null
                || at.toInstant().isBefore(basis.from())
                || !at.toInstant().isBefore(basis.until())
                || !basis.facts().path("complete").asBoolean(false)
                || !basis.facts().path("commissioned").isBoolean()) return Optional.empty();
        var periods =
                db.query(
                        """
            select removed_at,restored_at from specialty.energy where origin=? and removed_at is not null order by removed_at
            """,
                        (r, n) ->
                                new Interval(
                                        r.getObject(1, OffsetDateTime.class),
                                        r.getObject(2, OffsetDateTime.class)),
                        circuit);
        return Optional.of(new Evidence(basis.facts().path("commissioned").asBoolean(), periods));
    }

    public void remind() {
        var overdue =
                db.query(
                        """
            update specialty.energy set notified_at=? where kind='INTERLOCK' and removed_at is not null
                and restored_at is null and deadline<=? and notified_at is null returning id,created_by
            """,
                        (r, n) -> List.of(r.getObject(1, UUID.class), r.getObject(2, UUID.class)),
                        store.now(),
                        store.now());
        for (var pair : overdue) {
            notify.publish(
                    new NotifyCommand(
                            pair.getLast(),
                            "specialty.energy.overdue",
                            "URGENT",
                            "联锁摘除逾期",
                            "请立即核实恢复条件",
                            "ENERGY",
                            pair.getFirst()));
            notify.publishEvent(
                    new NotifyEventCommand(
                            ids.newId(),
                            "specialty.energy.overdue",
                            Map.of(),
                            "ENERGY",
                            pair.getFirst()));
        }
    }
}

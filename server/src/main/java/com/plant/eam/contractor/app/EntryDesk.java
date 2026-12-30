package com.plant.eam.contractor.app;

import static com.plant.eam.contractor.app.ContractorAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.contractor.app.GateForms.*;
import com.plant.eam.contractor.domain.GateRules;
import com.plant.eam.iam.api.*;
import com.plant.eam.integration.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "按当前办理人、单据属地和专业复核范围，后台动作只用锁定的原件")
public class EntryDesk {
    private final JdbcTemplate db;
    private final ContractorAccess access;
    private final GateAccess guard;
    private final GateReviewDesk review;
    private final LocationApi locations;
    private final OrgQueryApi org;
    private final NumberingApi numbers;
    private final ParamApi params;
    private final ContractorQualificationApi qualifications;
    private final ObjectMapper json;
    private final ObjectProvider<AccessLedger> grants;
    private final InspectionAssetApi locationChecks;

    public EntryDesk(
            JdbcTemplate db,
            ContractorAccess access,
            GateAccess guard,
            GateReviewDesk review,
            LocationApi locations,
            OrgQueryApi org,
            NumberingApi numbers,
            ParamApi params,
            ContractorQualificationApi qualifications,
            ObjectMapper json,
            ObjectProvider<AccessLedger> grants,
            InspectionAssetApi locationChecks) {
        this.locationChecks = locationChecks;
        this.db = db;
        this.access = access;
        this.guard = guard;
        this.review = review;
        this.locations = locations;
        this.org = org;
        this.numbers = numbers;
        this.params = params;
        this.qualifications = qualifications;
        this.json = json;
        this.grants = grants;
    }

    Original original(Map<String, Object> row) {
        return json.readValue(row.get("original").toString(), Original.class);
    }

    Requirement requirement(Map<String, Object> row) {
        return row.get("requirements") == null
                ? null
                : json.readValue(row.get("requirements").toString(), Requirement.class);
    }

    static final String TYPE = GateAccess.ENTRY;

    private List<Zone> zones(EntryInput input, UUID owner) {
        var refs = input.locations().stream().distinct().map(locations::get).toList();
        valid(refs.size() == input.locations().size());
        var actual = GateRules.owner(refs.stream().map(LocationRef::effectiveOwnerOrgId).toList());
        if (!actual.equals(owner)) throw absent();
        return refs.stream()
                .map(
                        location -> {
                            if (!"ACTIVE".equals(location.status())) throw conflict();
                            return db
                                    .query(
                                            """
                select group_code,key_area from contractor.access_group where location_id=? and owner_org_id=? and enabled for share
                """,
                                            (r, n) ->
                                                    new Zone(
                                                            location.id(),
                                                            location.name(),
                                                            r.getString(1),
                                                            r.getBoolean(2)),
                                            location.id(),
                                            owner)
                                    .stream()
                                    .findFirst()
                                    .orElseThrow(ContractorAccess::conflict);
                        })
                .toList();
    }

    boolean leader(Original original, LocalDate until) {
        var input = original.input();
        return GateRules.leader(
                input.items().stream().anyMatch(i -> i.category().equals("CAMERA")),
                original.zones().stream().anyMatch(Zone::keyArea),
                java.time.temporal.ChronoUnit.DAYS.between(input.validFrom(), until) + 1,
                params.requiredInteger("contractor.entry-leader-days"));
    }

    private String escort(UUID id, UUID owner) {
        if (id == null) return null;
        var ref = org.person(id);
        if (!"ACTIVE".equals(ref.status()) || !org.currentPostOrgUnitIds(id).contains(owner))
            throw absent();
        return ref.name();
    }

    private void parent(EntryInput input, UUID owner) {
        if (input.parentId() == null) return;
        var parent = guard.read(TYPE, input.parentId(), true, true);
        var first = original(parent).input();
        if (!"ACTIVE".equals(parent.get("status"))
                || !first.companyId().equals(input.companyId())
                || !first.entryType().equals(input.entryType())
                || !owner.equals(parent.get("owner_org_id"))
                || !first.locations().containsAll(input.locations())
                || first.parentId() != null
                || access.day().isAfter(GateAccess.date(parent, "valid_to"))
                || access.day().isBefore(first.validFrom())
                || input.validTo().isAfter(GateAccess.date(parent, "valid_to"))
                || input.validFrom().isBefore(first.validFrom())) throw conflict();
        for (var person : input.persons()) {
            if (first.persons().stream().anyMatch(p -> p.personId().equals(person.personId())))
                throw conflict();
            if (db.queryForObject(
                    """
                select exists(select 1 from contractor.entry_permit where parent_id=? and status not in ('CANCELLED','REJECTED')
                    and id<>? and original->'input'->'persons' @> jsonb_build_array(jsonb_build_object('personId',?::text)))
                """,
                    Boolean.class,
                    input.parentId(),
                    input.operationId(),
                    person.personId())) throw conflict();
        }
    }

    private Set<String> required(UUID company, Entrant person) {
        var codes = new HashSet<>(person.certificates());
        codes.addAll(
                db.queryForList(
                        """
            select distinct type_code from contractor.credential
            where company_id=? and person_id=? and kind='CERT' and critical and valid_from<=?
            """,
                        String.class,
                        company,
                        person.personId(),
                        access.day()));
        return codes;
    }

    private List<GatePerson> roster(EntryInput input, Requirement req, boolean lock) {
        var result = new ArrayList<GatePerson>();
        for (var p :
                input.persons().stream().sorted(Comparator.comparing(Entrant::personId)).toList()) {
            if (lock) access.lock(input.companyId(), p.personId());
            var evidence = qualifications.check(input.companyId(), p.personId());
            var name =
                    db.queryForObject(
                            "select name from contractor.ext_person where id=? and company_id=?",
                            String.class,
                            p.personId(),
                            input.companyId());
            var fit = GateRules.qualified(evidence, required(input.companyId(), p), Set.of());
            result.add(
                    new GatePerson(
                            p.personId(),
                            name,
                            fit,
                            req != null && evidence.passedLevels().containsAll(req.levels())));
        }
        return result;
    }

    boolean eligible(Map<String, Object> row, UUID person) {
        var req = requirement(row);
        var app = original(row).input();
        if (req == null || !validEscort(row, app)) return false;
        UUID owner = (UUID) row.get("owner_org_id");
        if (!db.queryForObject(
                """
            select exists(select 1 from contractor.company where id=? and owner_org_id=? and specialty_code=?)
            """,
                Boolean.class,
                app.companyId(),
                owner,
                row.get("specialty_code"))) return false;
        for (var zone : original(row).zones()) {
            if (!locationChecks.lockLocation(zone.locationId(), owner, false)
                    || !db.queryForObject(
                            """
                select exists(select 1 from contractor.access_group where location_id=? and owner_org_id=?
                    and group_code=? and key_area=? and enabled)
                """,
                            Boolean.class,
                            zone.locationId(),
                            owner,
                            zone.groupCode(),
                            zone.keyArea())) return false;
        }
        return app.persons().stream()
                .filter(p -> p.personId().equals(person))
                .anyMatch(
                        p ->
                                GateRules.qualified(
                                        qualifications.check(app.companyId(), person),
                                        required(app.companyId(), p),
                                        req.levels()));
    }

    private boolean validEscort(Map<String, Object> row, EntryInput app) {
        if (app.escortId() == null)
            return "CONSTRUCTION".equals(app.entryType()) && !requirement(row).escortRequired();
        var person = org.person(app.escortId());
        return "ACTIVE".equals(person.status())
                && org.currentPostOrgUnitIds(person.id()).contains(row.get("owner_org_id"));
    }

    public GateReceipt create(EntryInput input) {
        var actor = access.require("entry:apply");
        access.require("entry:view");
        access.require("person:view");
        var previous = guard.start(input.operationId(), "entry", input);
        if (previous != null) {
            guard.read(TYPE, previous.id(), false, true);
            return previous;
        }
        access.company(input.companyId(), true);
        var company =
                db.queryForMap(
                        "select owner_org_id,specialty_code from contractor.company where id=?",
                        input.companyId());
        UUID owner = (UUID) company.get("owner_org_id");
        if (!guard.host(owner)
                || !guard.allows(TYPE, null, owner, (String) company.get("specialty_code"), true))
            throw absent();
        valid(
                !input.validTo().isBefore(input.validFrom())
                        && !input.validTo().isBefore(access.day()));
        valid(
                input.persons().stream().map(Entrant::personId).distinct().count()
                        == input.persons().size());
        GateRules.escort(input.entryType(), false, input.escortId());
        escort(input.escortId(), owner);
        parent(input, owner);
        var original = new Original(input, zones(input, owner));
        if (roster(input, null, true).stream().anyMatch(p -> !p.qualified())) throw conflict();
        var id = input.operationId();
        db.update(
                """
            insert into contractor.entry_permit(id,doc_no,company_id,owner_org_id,specialty_code,status,parent_id,entry_type,
                valid_from,valid_to,purpose,original,leader_required,created_by)
            values(?,?,?,?,?,'DRAFT',?,?,?,?,?,?::jsonb,?,?)
            """,
                id,
                numbers.next(TYPE, Map.of()),
                input.companyId(),
                owner,
                company.get("specialty_code"),
                input.parentId(),
                input.entryType(),
                input.validFrom(),
                input.validTo(),
                input.purpose(),
                json.writeValueAsString(original),
                leader(original, input.validTo()),
                actor);
        guard.read(TYPE, id, false, true);
        return guard.finish(input.operationId(), id, "DRAFT", "entry.created");
    }

    private List<String> actions(Map<String, Object> row) {
        var actions = new ArrayList<String>();
        String status = (String) row.get("status");
        if (!guard.visible(TYPE, row, true)) return actions;
        boolean applies = access.has("entry:apply") && guard.host((UUID) row.get("owner_org_id"));
        boolean owner = access.actor().equals(row.get("created_by"));
        if (applies
                && owner
                && Set.of(
                                "DRAFT",
                                "REVIEWING",
                                "LEADER_REVIEW",
                                "SECURITY_REVIEW",
                                "TRAINING",
                                "LEADER",
                                "SECURITY",
                                "ISSUING")
                        .contains(status)) actions.add("cancel");
        if (applies && Set.of("ACTIVE", "EXPIRED").contains(status)) {
            actions.add("close");
            if ("ACTIVE".equals(status)
                    && !access.day().isAfter(GateAccess.date(row, "valid_to"))
                    && !access.day().isBefore(GateAccess.date(row, "valid_from"))) {
                if (row.get("parent_id") == null) actions.add("add-persons");
                if (access.has("material:apply")) actions.add("register-goods");
            }
        }
        if (access.day().isAfter(GateAccess.date(row, "valid_to"))) return actions;
        boolean waiting = !original(row).input().items().isEmpty();
        if (applies && owner) {
            switch (status) {
                case "DRAFT" -> {
                    if (!waiting) actions.add("submit");
                }
                case "LEADER" -> actions.add("leader");
                case "TRAINING" -> actions.add("recheck");
                case "SECURITY" -> actions.add("security");
                case "ACTIVE" -> {
                    if (row.get("extension") == null
                            && row.get("parent_id") == null
                            && !access.day().isBefore(GateAccess.date(row, "valid_from")))
                        actions.add("extend");
                }
            }
        }
        if ("ISSUING".equals(status) && !waiting && access.has("pass:issue")) actions.add("issue");
        return actions;
    }

    EntryCard card(Map<String, Object> row) {
        UUID id = (UUID) row.get("id");
        var o = original(row);
        var in = o.input();
        var company =
                db.queryForObject(
                        "select name from contractor.company where id=?",
                        String.class,
                        in.companyId());
        return new EntryCard(
                id,
                (String) row.get("doc_no"),
                (String) row.get("status"),
                (int) row.get("version"),
                company,
                in,
                in.escortId() == null ? null : org.person(in.escortId()).name(),
                GateAccess.date(row, "valid_to"),
                o.zones(),
                roster(in, requirement(row), false),
                (boolean) row.get("leader_required"),
                guard.reviews(id),
                actions(row));
    }

    public List<EntryCard> entries(UUID id) {
        access.require("entry:view");
        if (id != null) return List.of(card(guard.read(TYPE, id, false, false)));
        return db.queryForList("select * from contractor.entry_permit order by id desc").stream()
                .filter(row -> guard.visible(TYPE, row, false))
                .map(this::card)
                .toList();
    }

    void status(UUID id, String status, UUID actor) {
        db.update(
                """
            update contractor.entry_permit set status=?,updated_at=?,updated_by=?,version=version+1,
            closed_at=case when ?='CLOSED' then ? else closed_at end where id=?
            """,
                status,
                access.now(),
                actor,
                status,
                access.now(),
                id);
    }

    void trainingUpdated(UUID company, UUID person) {
        for (var id :
                db.queryForList(
                        """
            select id from contractor.entry_permit where company_id=? and status='TRAINING'
                and original->'input'->'persons' @> jsonb_build_array(jsonb_build_object('personId',?::text))
            order by id
            """,
                        UUID.class,
                        company,
                        person)) advance(id);
    }

    void advance(UUID id) {
        var row = guard.row(TYPE, id, true);
        if (!"TRAINING".equals(row.get("status"))) return;
        var app = original(row).input();
        if (roster(app, requirement(row), false).stream()
                .allMatch(p -> p.qualified() && p.trained())) {
            status(id, "SECURITY", null);
            guard.audit("entry.training-ready", TYPE, id);
        }
    }

    public GateReceipt action(UUID id, String action, GateCommand cmd) {
        var actor = access.require("issue".equals(action) ? "pass:issue" : "entry:apply");
        access.require("entry:view");
        var before = guard.read(TYPE, id, false, true);
        UUID company = (UUID) before.get("company_id");
        db.queryForObject(
                "select id from contractor.company where id=? for update", UUID.class, company);
        var row = guard.read(TYPE, id, true, true);
        if (!action.equals("issue")) guard.hostWrite(TYPE, row);
        if (!Set.of("issue", "cancel", "recheck", "close").contains(action)
                && !actor.equals(row.get("created_by"))) throw absent();
        var previous = guard.start(cmd.operationId(), action + id, cmd);
        if (previous != null) return previous;
        if (!cmd.version().equals(row.get("version")) || !actions(row).contains(action))
            throw conflict();
        var o = original(row);
        var in = o.input();
        var owner = (UUID) row.get("owner_org_id");
        var until = GateAccess.date(row, "valid_to");
        var status = (String) row.get("status");
        if (!Set.of("close", "cancel").contains(action)) {
            if (!zones(in, owner).equals(o.zones()) || !in.items().isEmpty()) throw conflict();
            if (!db.queryForObject(
                    "select exists(select 1 from contractor.company where id=? and owner_org_id=? and specialty_code=?)",
                    Boolean.class,
                    company,
                    owner,
                    row.get("specialty_code"))) throw absent();
            parent(in, owner);
            escort(in.escortId(), owner);
            var req =
                    action.equals("submit")
                            ? review.requirement(id, in.entryType())
                            : requirement(row);
            GateRules.escort(in.entryType(), req.escortRequired(), in.escortId());
            if (roster(in, req, true).stream()
                    .anyMatch(
                            p ->
                                    !p.qualified()
                                            || Set.of("issue", "security", "extend")
                                                            .contains(action)
                                                    && !p.trained())) throw conflict();
            if (action.equals("submit"))
                db.update(
                        "update contractor.entry_permit set requirements=?::jsonb,leader_required=? where id=?",
                        json.writeValueAsString(req),
                        leader(o, until),
                        id);
        }
        var days = (int) java.time.temporal.ChronoUnit.DAYS.between(in.validFrom(), until) + 1;
        boolean key = o.zones().stream().anyMatch(Zone::keyArea);
        switch (action) {
            case "submit" -> {
                review.review(
                        TYPE,
                        id,
                        "APPROVAL",
                        "CTR_ENTRY_FLOW",
                        Map.of(
                                "entry.type",
                                in.entryType(),
                                "entry.keyArea",
                                key,
                                "entry.days",
                                days,
                                "entry.carriesCamera",
                                false,
                                "entry.ownerOrgId",
                                owner,
                                "entry.leaderRequired",
                                leader(o, until)));
                status = "REVIEWING";
            }
            case "leader" -> {
                review.review(
                        TYPE,
                        id,
                        "LEADER",
                        "CTR_LEADER_FLOW",
                        Map.of(
                                "entry.type",
                                in.entryType(),
                                "entry.days",
                                days,
                                "entry.keyArea",
                                key,
                                "entry.carriesCamera",
                                false));
                status = "LEADER_REVIEW";
            }
            case "security" -> {
                review.review(
                        TYPE,
                        id,
                        "SECURITY",
                        "CTR_SECURITY_FLOW",
                        Map.of("entry.type", in.entryType(), "entry.ownerOrgId", owner));
                status = "SECURITY_REVIEW";
            }
            case "extend" -> {
                valid(
                        cmd.until() != null
                                && cmd.until().isAfter(until)
                                && cmd.reason() != null
                                && !cmd.reason().isBlank());
                if (leader(o, cmd.until()) && !(boolean) row.get("leader_required"))
                    throw conflict();
                if (db.queryForObject(
                        "select exists(select 1 from contractor.pass where entry_id=? and status<>'VALID')",
                        Boolean.class,
                        id)) throw conflict();
                review.review(
                        TYPE,
                        id,
                        "EXTEND",
                        "CTR_EXTEND_FLOW",
                        Map.of(
                                "entry.type",
                                in.entryType(),
                                "extend.days",
                                Math.toIntExact(
                                        java.time.temporal.ChronoUnit.DAYS.between(
                                                until, cmd.until()))));
                db.update(
                        "update contractor.entry_permit set extension=? where id=?",
                        cmd.until(),
                        id);
                db.update(
                        "update contractor.entry_review set facts=facts||jsonb_build_object('reason',?::text,'until',?::date) where doc_id=? and result is null",
                        cmd.reason(),
                        cmd.until(),
                        id);
            }
            case "recheck" -> {
                advance(id);
                status = (String) guard.row(TYPE, id, false).get("status");
            }
            case "issue" -> {
                var approvals =
                        guard.reviews(id).stream()
                                .filter(r -> "APPROVED".equals(r.result()))
                                .map(GateReview::stage)
                                .toList();
                if (!approvals.containsAll(List.of("APPROVAL", "SECURITY"))
                        || leader(o, until) && !approvals.contains("LEADER")) throw conflict();
                for (var person : in.persons()) {
                    var pass =
                            db.queryForObject(
                                    """
                        insert into contractor.pass(entry_id,person_id,status,valid_from,valid_to,created_by)
                        values(?,?,'VALID',?,?,?) returning id
                        """,
                                    UUID.class,
                                    id,
                                    person.personId(),
                                    in.validFrom(),
                                    until,
                                    actor);
                    grants.getObject().sync(pass);
                }
                status = "ACTIVE";
                guard.alert("entry.active", TYPE, id, (UUID) row.get("created_by"), "准入证已签发");
            }
            case "cancel" -> {
                review.cancel(id);
                status = "CANCELLED";
            }
            case "close" -> {
                if (row.get("extension") != null) {
                    review.cancel(id);
                    db.update("update contractor.entry_permit set extension=null where id=?", id);
                }
                if (db.queryForObject(
                        "select exists(select 1 from contractor.entry_permit where parent_id=? and status not in ('CLOSED','REJECTED','CANCELLED'))",
                        Boolean.class,
                        id)) throw conflict();
                for (var pass :
                        db.queryForList(
                                "select id from contractor.pass where entry_id=? order by person_id for update",
                                UUID.class,
                                id)) grants.getObject().invalidate(pass, "REVOKED", "属地清退");
                for (var p : in.persons())
                    if (!db.queryForObject(
                            """
                    select exists(select 1 from contractor.pass where person_id=? and entry_id<>? and status='VALID')
                    """,
                            Boolean.class,
                            p.personId(),
                            id)) qualifications.attendance(company, p.personId(), true);
                if (db.queryForObject(
                        "select exists(select 1 from contractor.material_pass where entry_id=? and status='IN_PLANT')",
                        Boolean.class,
                        id)) guard.alert("material.outstanding", TYPE, id, actor, "退场仍有物资未带出");
                status = "CLOSED";
            }
            default -> throw conflict();
        }
        status(id, status, actor);
        guard.read(TYPE, id, false, true);
        return guard.finish(cmd.operationId(), id, status, "entry." + action);
    }
}

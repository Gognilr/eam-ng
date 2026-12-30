package com.plant.eam.hazard.app;

import static com.plant.eam.hazard.api.HazardModel.*;
import static com.plant.eam.hazard.api.PreventionModel.*;
import static com.plant.eam.hazard.app.HazardAccess.*;
import static com.plant.eam.hazard.app.PreventionStore.*;
import static com.plant.eam.hazard.domain.GovernanceRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.AssetReferenceLockApi;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.inspection.api.ExecutionModel.InspectionReading;
import com.plant.eam.inspection.api.RiskCheckPlanApi;
import com.plant.eam.notify.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "每次核原属地、关联实物与位置，措施编号不得越范围指定，记录复用巡检本人核权")
public class RiskDesk {
    private final PreventionStore s;
    private final JdbcTemplate db;
    private final AssetReferenceLockApi assets;
    private final RiskCheckPlanApi plans;
    private final RiskMaps maps;
    private static final List<String> LEVELS = List.of("LOW", "MEDIUM", "HIGH", "MAJOR");

    RiskDesk(
            PreventionStore s,
            AssetReferenceLockApi assets,
            RiskCheckPlanApi plans,
            RiskMaps maps) {
        this.s = s;
        db = s.db;
        this.assets = assets;
        this.plans = plans;
        this.maps = maps;
    }

    private UserPrincipal actor(boolean write) {
        var p = s.actor(false, RISK_VIEW);
        if (write) {
            if (!s.access.has(p, EDIT) || !s.switches.enabledForWrite(RISK)) throw denied();
            s.guard(
                    p,
                    EDIT,
                    () -> {
                        if (!s.access.has(p, RISK_VIEW)) throw denied();
                    });
        } else if (!s.status.isEnabled(RISK)) throw denied();
        return p;
    }

    private boolean visible(UserPrincipal p, RiskAssessment body, boolean write) {
        var t = body.target();
        var m = body.measure();
        return s.access.covers(p, t.owner(), write)
                && (t.location() == null
                        || s.access.has(p, "asset:location:view")
                                && s.access.read("ASSET_LOCATION", t.location()))
                && (t.equipment() == null
                        || s.access.has(p, "asset:equipment:view")
                                && s.access.read("EQUIPMENT", t.equipment()))
                && s.access.has(p, "sys:person:view")
                && s.access.read("ORG_PERSON", t.mainOwner())
                && s.access.read("ORG_PERSON", t.technicalOwner())
                && s.access.read("ORG_PERSON", t.operator())
                && (m.reference() == null || s.access.read(m.referenceType(), m.reference()));
    }

    private RiskLine row(java.sql.ResultSet q, int n) throws java.sql.SQLException {
        return new RiskLine(
                q.getObject(1, UUID.class),
                s.json.readValue(q.getString(2), RiskAssessment.class),
                q.getBigDecimal(3),
                LEVELS.get(q.getInt(4)),
                LEVELS.get(q.getInt(5)),
                q.getObject(6, UUID.class),
                q.getInt(7));
    }

    private List<RiskLine> lines(UserPrincipal p, UUID id) {
        var visibleRows =
                db
                        .query(
                                """
            select m.id,m.detail,e.score,e.grade,e.grade,m.plan_id,m.version
            from hazard.risk_measure m join hazard.risk_event e on e.id=m.event_id
            join hazard.risk_unit u on u.id=e.unit_id order by m.created_at desc,m.id
            """,
                                this::row)
                        .stream()
                        .filter(v -> visible(p, v.detail(), false))
                        .toList();
        var highest = new HashMap<String, Integer>();
        for (var line : visibleRows)
            highest.merge(line.detail().target().code(), LEVELS.indexOf(line.level()), Math::max);
        return visibleRows.stream()
                .filter(v -> id == null || v.id().equals(id))
                .map(
                        v ->
                                new RiskLine(
                                        v.id(),
                                        v.detail(),
                                        v.score(),
                                        v.level(),
                                        LEVELS.get(highest.get(v.detail().target().code())),
                                        v.plan(),
                                        v.version()))
                .toList();
    }

    private RiskLine get(UserPrincipal p, UUID id, boolean write) {
        if (write)
            db.queryForList(
                    "select id from hazard.risk_measure where id=? for update", UUID.class, id);
        return lines(p, id).stream()
                .filter(v -> visible(p, v.detail(), write))
                .findFirst()
                .orElseThrow(HazardAccess::missing);
    }

    public RiskBoard board() {
        var p = actor(false);
        var actions = new ArrayList<String>();
        if (s.access.has(p, EDIT)) {
            actions.addAll(List.of("method", "assess", "map"));
            if (s.access.has(p, "inspection:plan:edit")) actions.add("sync-check-plan");
        }
        if (s.access.has(p, "inspection:record:view")) actions.add("check-records");
        var methods =
                db.query(
                        "select definition from hazard.risk_method order by code",
                        (q, n) -> s.json.readValue(q.getString(1), RiskMethod.class));
        var rows = lines(p, null);
        if (actor(false) != p) throw denied();
        return new RiskBoard(methods, rows, maps.read(p), actions);
    }

    public UUID method(UUID key, RiskMethod body) {
        var p = actor(true);
        check(text(body.code()).matches("[A-Z0-9_]{1,40}"));
        text(body.name());
        check(
                body.factors() != null
                        && body.choices() != null
                        && body.choices().size() == criteria(body.factors()).size());
        for (var choices : body.choices()) {
            check(
                    choices != null
                            && !choices.isEmpty()
                            && choices.stream().allMatch(v -> v != null && v.signum() > 0)
                            && new TreeSet<>(choices).size() == choices.size());
        }
        if (body.matrix() != null)
            for (var row : body.matrix())
                check(row != null && row.stream().allMatch(v -> v != null && v.signum() > 0));
        check(body.limits() != null && body.limits().stream().noneMatch(Objects::isNull));
        assess(
                body.choices(),
                body.choices().stream().map(List::getFirst).toList(),
                body.matrix(),
                body.limits());
        return s.once(
                key,
                p,
                "risk.method",
                body,
                () -> {
                    var next =
                            new RiskMethod(
                                    body.code(),
                                    body.name(),
                                    body.factors(),
                                    body.choices(),
                                    body.matrix(),
                                    body.limits(),
                                    body.enabled(),
                                    body.version() == null ? 0 : body.version() + 1);
                    if (body.version() == null)
                        return db.queryForObject(
                                """
                insert into hazard.risk_method(code,definition,created_by) values(?,?::jsonb,?) returning id
                """,
                                UUID.class,
                                body.code(),
                                s.encode(next),
                                p.userId());
                    return db
                            .queryForList(
                                    """
                update hazard.risk_method set definition=?::jsonb,updated_at=?,updated_by=?,version=version+1
                where code=? and version=? returning id
                """,
                                    UUID.class,
                                    s.encode(next),
                                    s.now(),
                                    p.userId(),
                                    body.code(),
                                    body.version())
                            .stream()
                            .findFirst()
                            .orElseThrow(HazardAccess::changed);
                });
    }

    public RiskLine register(UUID key, RiskAssessment b) {
        var p = actor(true);
        var t = b.target();
        var m = b.measure();
        text(t.code());
        text(t.name());
        text(b.unit());
        text(b.event());
        text(b.consequence());
        text(m.content());
        check(
                t.owner() != null
                        && (t.location() != null || t.equipment() != null || t.workType() != null));
        check(
                Set.of("ENGINEERING", "MAINTENANCE", "OPERATION", "EMERGENCY", "MANAGEMENT")
                        .contains(text(m.category())));
        check((m.referenceType() == null) == (m.reference() == null));
        if (m.reference() != null)
            check(Set.of("EQUIPMENT", "INTERLOCK", "SAFETY_ACCESSORY").contains(m.referenceType()));
        if (!visible(p, b, true) || !visible(p, b, false)) throw missing();
        var id =
                s.once(
                        key,
                        p,
                        "risk.assess",
                        b,
                        () -> {
                            if (t.location() != null) {
                                var location = assets.lockLocation(t.location());
                                if (!"ACTIVE".equals(location.status())
                                        || !t.owner().equals(location.effectiveOwnerOrgId()))
                                    throw missing();
                            }
                            if (t.equipment() != null) {
                                var asset = assets.lockEquipment(t.equipment());
                                if (!t.owner().equals(asset.ownerOrgId())
                                        || t.location() != null
                                                && !t.location().equals(asset.locationId()))
                                    throw missing();
                            }
                            if (t.workType() != null)
                                s.catalog.requireEnabledForReference(
                                        "PERMIT_WORK_TYPE", text(t.workType()));
                            for (var owner :
                                    Arrays.asList(t.mainOwner(), t.technicalOwner(), t.operator()))
                                s.requirePerson(p, owner, null);
                            var method =
                                    db
                                            .query(
                                                    "select definition from hazard.risk_method where code=? and version=? for share",
                                                    (q, n) ->
                                                            s.json.readValue(
                                                                    q.getString(1),
                                                                    RiskMethod.class),
                                                    b.method(),
                                                    b.methodVersion())
                                            .stream()
                                            .filter(RiskMethod::enabled)
                                            .findFirst()
                                            .orElseThrow(HazardAccess::changed);
                            var score =
                                    assess(
                                            method.choices(),
                                            b.factors(),
                                            method.matrix(),
                                            method.limits());
                            db.update(
                                    "insert into hazard.risk_object(code,owner_org_id,definition,created_by) values(?,?,?::jsonb,?) on conflict do nothing",
                                    t.code(),
                                    t.owner(),
                                    s.encode(t),
                                    p.userId());
                            var object =
                                    db
                                            .queryForList(
                                                    "select id from hazard.risk_object where code=? and definition=?::jsonb",
                                                    UUID.class,
                                                    t.code(),
                                                    s.encode(t))
                                            .stream()
                                            .findFirst()
                                            .orElseThrow(HazardAccess::missing);
                            db.update(
                                    "insert into hazard.risk_unit(object_id,name,created_by) values(?,?,?) on conflict do nothing",
                                    object,
                                    b.unit(),
                                    p.userId());
                            var unit =
                                    db.queryForObject(
                                            "select id from hazard.risk_unit where object_id=? and name=?",
                                            UUID.class,
                                            object,
                                            b.unit());
                            var assessment =
                                    s.encode(
                                            Map.of(
                                                    "consequence",
                                                    b.consequence(),
                                                    "factors",
                                                    b.factors()));
                            db.update(
                                    """
                insert into hazard.risk_event(unit_id,name,score,grade,method,assessment,created_by)
                values(?,?,?,?,?::jsonb,?::jsonb,?) on conflict do nothing
                """,
                                    unit,
                                    b.event(),
                                    score.value(),
                                    LEVELS.indexOf(score.level()),
                                    s.encode(method),
                                    assessment,
                                    p.userId());
                            var event =
                                    db
                                            .queryForList(
                                                    """
                select id from hazard.risk_event where unit_id=? and name=? and method=?::jsonb and assessment=?::jsonb
                """,
                                                    UUID.class,
                                                    unit,
                                                    b.event(),
                                                    s.encode(method),
                                                    assessment)
                                            .stream()
                                            .findFirst()
                                            .orElseThrow(HazardAccess::changed);
                            return db.queryForObject(
                                    "insert into hazard.risk_measure(event_id,detail,created_by) values(?,?::jsonb,?) returning id",
                                    UUID.class,
                                    event,
                                    s.encode(b),
                                    p.userId());
                        });
        s.guard(p, EDIT, () -> get(p, id, true));
        return get(p, id, true);
    }

    public RiskLine schedule(UUID id, UUID key, RiskPlan body) {
        var p = actor(true);
        if (!s.access.has(p, "inspection:plan:edit")) throw denied();
        var old = get(p, id, true);
        s.once(
                key,
                p,
                "risk.schedule/" + id,
                body,
                () -> {
                    if (body.version() != old.version()) throw changed();
                    var t = old.detail().target();
                    if (!t.owner().equals(body.definition().ownerOrgId())
                            || body.equipment() == null
                            || t.equipment() != null && !t.equipment().equals(body.equipment())
                            || !s.access.read("EQUIPMENT", body.equipment())) throw missing();
                    var equipment = assets.lockEquipment(body.equipment());
                    if (!t.owner().equals(equipment.ownerOrgId())
                            || t.location() != null && !t.location().equals(equipment.locationId()))
                        throw missing();
                    var plan =
                            plans.upsertRiskCheckPlan(
                                    id,
                                    old.plan(),
                                    body.equipment(),
                                    body.checkItem(),
                                    text(body.content()),
                                    body.definition());
                    db.update(
                            """
                update hazard.risk_measure set plan_id=?,plan=?::jsonb,updated_at=?,updated_by=?,version=version+1 where id=?
                """,
                            plan,
                            s.encode(body),
                            s.now(),
                            p.userId(),
                            id);
                    return id;
                });
        s.guard(p, EDIT, () -> get(p, id, true));
        return get(p, id, true);
    }

    public List<InspectionReading> records(UUID id) {
        var row = get(actor(false), id, false);
        if (row.plan() == null) throw missing();
        return plans.records(id, row.plan());
    }

    public HazardMap saveMap(UUID key, HazardMap map) {
        var p = actor(true);
        s.once(key, p, "risk.map", map, () -> maps.save(p, map));
        return maps.read(p);
    }
}

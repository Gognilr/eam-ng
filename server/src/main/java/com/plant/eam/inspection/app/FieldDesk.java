package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.FieldModel.*;
import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.inspection.app.AnomalyStore.*;
import com.plant.eam.inspection.domain.*;
import com.plant.eam.org.api.OrgQueryApi;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "按责任单位与发起属地、专项子任务、特护设备及原实物逐项复核，终端只返回本人分派")
public class FieldDesk {
    static final String SPECIAL = "SPECIAL_CHECK",
            CARE = "INSP_CARE",
            ISSUE = "inspection:special:issue",
            PROGRESS = "inspection:special:view",
            TEMPLATE = "inspection:special:edit",
            TEAM = "inspection:care:edit",
            RECORD = "inspection:care:record";
    final JdbcTemplate db;
    final ObjectMapper json;
    final InspectionAccess access;
    final InspectionReceipts receipts;
    final FieldEvidence evidence;
    final FieldAccess field;
    final Ids ids;
    final OrgQueryApi org;
    private final Checkpoints points;
    private final InspectionDirectory directory;
    private final AnomalyIntake intake;
    private final AnomalyAccess visibility;
    private final AnomalyStore anomalies;
    private final LocationApi locations;
    private final SpecialReminders reminders;

    FieldDesk(
            ExecutionStore store,
            InspectionAccess access,
            InspectionReceipts receipts,
            FieldEvidence evidence,
            FieldAccess field,
            Ids ids,
            OrgQueryApi org,
            Checkpoints points,
            InspectionDirectory directory,
            AnomalyIntake intake,
            AnomalyAccess visibility,
            AnomalyStore anomalies,
            LocationApi locations,
            SpecialReminders reminders) {
        this.reminders = reminders;
        db = store.db;
        json = store.json;
        this.access = access;
        this.receipts = receipts;
        this.evidence = evidence;
        this.field = field;
        this.ids = ids;
        this.org = org;
        this.points = points;
        this.directory = directory;
        this.intake = intake;
        this.visibility = visibility;
        this.anomalies = anomalies;
        this.locations = locations;
    }

    UserPrincipal actor(boolean mobile) {
        var user = mobile ? field.verified(null) : access.actor();
        if (mobile != (user.deviceId() != null)
                || user.orgUnitId() == null
                || user.personId() == null) throw denied();
        return user;
    }

    boolean has(String permission) {
        return access.permissions.has(access.actor().userId(), permission);
    }

    boolean visible(UUID actor, String type, UUID id) {
        var user = actor(access.actor().deviceId() != null);
        if (!user.userId().equals(actor) || !access.checker.canRead(type, id)) return false;
        if (SPECIAL.equals(type)) return special(id, user) != null;
        if (!CARE.equals(type)) return false;
        return db
                .query(
                        "select equipment_id,owner_org_id,team from inspection.care_unit where id=?",
                        (r, n) -> {
                            var e = r.getObject(1, UUID.class);
                            if (!access.checker.canRead(EQUIP, e)
                                    || !r.getObject(2, UUID.class)
                                            .equals(access.equipment.get(e).ownerOrgId()))
                                return false;
                            return user.deviceId() == null && has(TEAM)
                                    || has(RECORD)
                                            && Arrays.stream(
                                                            json.readValue(
                                                                    r.getString(3),
                                                                    CareMember[].class))
                                                    .anyMatch(
                                                            m ->
                                                                    m.personId()
                                                                            .equals(
                                                                                    user
                                                                                            .personId()));
                        },
                        id)
                .stream()
                .anyMatch(Boolean::booleanValue);
    }

    void finish(
            InspectionReceipts.Request req,
            UUID id,
            int version,
            String type,
            String permission,
            Runnable check) {
        var user = req.actor();
        receipts.finish(req, id, version, access.now());
        access.record(
                req.action(), type, id, user, Map.of("version", version, "operation", req.key()));
        access.guard(
                user,
                permission,
                () -> {
                    if (actor(user.deviceId() != null) != user) throw denied();
                    check.run();
                });
    }

    private SpecialTemplate template(UUID id) {
        if (!has(TEMPLATE) && !has(ISSUE)) throw denied();
        return db
                .query(
                        "select owner_org_id,name,items from inspection.special_template where id=?",
                        (r, n) -> {
                            UUID owner = r.getObject(1, UUID.class);
                            access.owner(SPECIAL, owner, false);
                            return new SpecialTemplate(
                                    id,
                                    owner,
                                    r.getString(2),
                                    List.of(json.readValue(r.getString(3), String[].class)),
                                    has(ISSUE) && access.scope(SPECIAL, true).includes(owner)
                                            ? List.of("issue")
                                            : List.of());
                        },
                        id)
                .stream()
                .findFirst()
                .orElseThrow(InspectionAccess::missing);
    }

    public InspectionDesk desk(boolean mobile) {
        var user = actor(mobile);
        var actions = new ArrayList<String>();
        var templates = new ArrayList<SpecialTemplate>();
        var tasks = new ArrayList<SpecialTask>();
        if (!mobile && has(TEMPLATE)) actions.add("template");
        if (!mobile && (has(ISSUE) || has(TEMPLATE)))
            for (var id :
                    db.queryForList(
                            "select id from inspection.special_template order by created_at desc",
                            UUID.class)) {
                try {
                    templates.add(template(id));
                } catch (BizException hidden) {
                    /* 排除无权模板 */
                }
            }
        boolean overview = !mobile && (has(ISSUE) || has(PROGRESS));
        if (overview || has(FieldAccess.EXECUTE))
            for (var id :
                    db.queryForList(
                            """
                    select id from inspection.special_subtask where ? or org_id=? order by created_at desc,id
                    """,
                            UUID.class,
                            overview,
                            user.orgUnitId())) {
                try {
                    tasks.add(special(id, user));
                } catch (BizException hidden) {
                    /* 逐笔核范围 */
                }
            }
        if (user != actor(mobile)) throw denied();
        return new InspectionDesk(actions, templates, tasks, List.of());
    }

    public FieldResult create(SpecialTemplateInput body, UUID key) {
        var user = actor(false);
        access.require(TEMPLATE);
        directory.org(body.ownerOrgId(), true, false);
        access.owner(SPECIAL, body.ownerOrgId(), true);
        var r = receipts.request(key, user, "special.template", body);
        if (r.replay() != null) return new FieldResult(template(r.replay().id()).id());
        var id = ids.newId();
        written(
                db.update(
                        """
                insert into inspection.special_template(id,created_at,created_by,owner_org_id,name,items)
                values(?,?,?,?,?,cast(? as jsonb))
                """,
                        id,
                        access.now(),
                        user.userId(),
                        body.ownerOrgId(),
                        body.name(),
                        json.writeValueAsString(body.items())));
        finish(r, id, 0, SPECIAL, TEMPLATE, () -> access.owner(SPECIAL, body.ownerOrgId(), true));
        return new FieldResult(id);
    }

    private void scope(String kind, UUID id, boolean write) {
        if ("CLASS".equals(kind)) access.classification(id, false, write);
        else {
            if (!Set.of("UNIT", "AREA").contains(kind)) throw bad();
            access.checker.requireRead("ASSET_LOCATION", id);
            var loc = directory.location(id, write);
            if (!kind.equals(loc.nodeType())) throw bad();
        }
    }

    public FieldResult issue(UUID id, SpecialIssue input, UUID key) {
        var user = actor(false);
        access.require(ISSUE);
        var t = template(id);
        if (!t.availableActions().contains("issue")) throw missing();
        var r = receipts.request(key, user, "special.issue", id, input);
        scope(input.scopeKind(), input.scopeId(), true);
        for (var unit : FieldRules.units(input.organizations())) {
            directory.org(unit, true, false);
            access.owner(SPECIAL, unit, true);
        }
        if (r.replay() != null) return new FieldResult(r.replay().id());
        version(input.checkpointId(), input.checkpointVersion());
        if (input.checkpointId() != null) {
            var p = points.read(input.checkpointId(), false, true);
            if (!p.bound()
                    || !p.enabled()
                    || p.version() != input.checkpointVersion()
                    || !"CLASS".equals(input.scopeKind())
                            && !locations.isUnder(p.locationId(), input.scopeId())) throw changed();
        }
        var now = access.now();
        if (!input.dueAt().isAfter(now)) throw bad();
        var check = ids.newId();
        written(
                db.update(
                        """
                insert into inspection.special_check(id,created_at,created_by,template_id,scope_kind,scope_id,
                due_at,checkpoint_id,checkpoint_version) values (?,?,?,?,?,?,?,?,?)
                """,
                        check,
                        now,
                        user.userId(),
                        id,
                        input.scopeKind(),
                        input.scopeId(),
                        input.dueAt(),
                        input.checkpointId(),
                        input.checkpointVersion()));
        for (var unit : input.organizations()) {
            var subtask = ids.newId();
            written(
                    db.update(
                            """
                    insert into inspection.special_subtask(id,check_id,created_at,created_by,org_id) values (?,?,?,?,?)
                    """,
                            subtask,
                            check,
                            now,
                            user.userId(),
                            unit));
            reminders.issued(subtask, unit);
        }
        finish(
                r,
                check,
                0,
                SPECIAL,
                ISSUE,
                () -> {
                    access.owner(SPECIAL, t.ownerOrgId(), true);
                    scope(input.scopeKind(), input.scopeId(), false);
                    input.organizations().forEach(unit -> access.owner(SPECIAL, unit, true));
                });
        return new FieldResult(check);
    }

    private SpecialTask special(UUID id, UserPrincipal user) {
        access.checker.requireRead(SPECIAL, id);
        return db
                .query(
                        """
                select s.version,s.org_id,c.id,c.version,c.scope_kind,c.scope_id,c.due_at,c.closed_at,t.name,t.items,
                c.checkpoint_id,p.name,t.owner_org_id from inspection.special_subtask s
                join inspection.special_check c on c.id=s.check_id join inspection.special_template t on t.id=c.template_id
                left join inspection.checkpoint p on p.id=c.checkpoint_id where s.id=?
                """,
                        (r, n) -> {
                            var unit = r.getObject(2, UUID.class);
                            var scopeId = r.getObject(6, UUID.class);
                            boolean overview =
                                    user.deviceId() == null
                                            && (has(ISSUE) || has(PROGRESS))
                                            && access.scope(SPECIAL, false)
                                                    .includes(r.getObject(13, UUID.class));
                            boolean issuer =
                                    overview
                                            && has(ISSUE)
                                            && access.scope(SPECIAL, true)
                                                    .includes(r.getObject(13, UUID.class));
                            boolean mine =
                                    user.orgUnitId().equals(unit) && has(FieldAccess.EXECUTE);
                            if (!overview && !mine || !"ACTIVE".equals(org.unit(unit).status()))
                                throw missing();
                            scope(r.getString(5), scopeId, false);
                            var point = r.getObject(11, UUID.class);
                            if (point != null && !directory.visiblePoint(point)) throw missing();
                            var items = List.of(json.readValue(r.getString(10), String[].class));
                            var results =
                                    db.query(
                                            """
                    select * from inspection.special_record where subtask_id=? order by seq
                    """,
                                            (row, index) -> {
                                                var machine =
                                                        row.getObject("equipment_id", UUID.class);
                                                if (machine != null)
                                                    access.checker.requireRead(EQUIP, machine);
                                                var anomaly =
                                                        row.getObject("anomaly_id", UUID.class);
                                                String state = null;
                                                if (anomaly != null
                                                        && has(AnomalyStore.VIEW)
                                                        && access.checker.canRead(
                                                                AnomalyStore.DOC, anomaly)) {
                                                    var a = anomalies.get(anomaly, false);
                                                    if (visibility.allowed(a, false))
                                                        state = a.status();
                                                }
                                                return new SpecialResult(
                                                        row.getObject("id", UUID.class),
                                                        row.getInt("seq"),
                                                        row.getString("result"),
                                                        row.getString("note"),
                                                        row.getObject(
                                                                "occurred_at",
                                                                OffsetDateTime.class),
                                                        row.getObject(
                                                                "created_at", OffsetDateTime.class),
                                                        row.getObject("person_id", UUID.class),
                                                        machine,
                                                        state == null ? null : anomaly,
                                                        state,
                                                        AnomalyStore.photos(row, "photo_ids"));
                                            },
                                            id);
                            var actions = new ArrayList<String>();
                            boolean closed = r.getObject(8) != null;
                            if (!closed
                                    && mine
                                    && access.scope(SPECIAL, true).includes(unit)
                                    && results.size() < items.size()
                                    && (point == null || user.deviceId() != null))
                                actions.add("record");
                            if (!closed
                                    && issuer
                                    && results.size() == items.size()
                                    && allDone(r.getObject(3, UUID.class))) actions.add("close");
                            var annual =
                                    db.queryForList(
                                            "select equipment_id from inspection.annual_equipment where check_id=?",
                                            UUID.class,
                                            r.getObject(3, UUID.class));
                            String taskName = r.getString(9);
                            if (!annual.isEmpty()) {
                                var equipment = access.equipment.get(annual.getFirst());
                                if (!equipment.classId().equals(scopeId)) throw missing();
                                taskName =
                                        taskName
                                                + " · "
                                                + equipment.equipCode()
                                                + " · "
                                                + equipment.name();
                            }
                            return new SpecialTask(
                                    id,
                                    r.getObject(3, UUID.class),
                                    r.getInt(1),
                                    r.getInt(4),
                                    taskName,
                                    r.getString(5),
                                    scopeId,
                                    unit,
                                    org.unit(unit).name(),
                                    r.getObject(7, OffsetDateTime.class),
                                    r.getString(12),
                                    items,
                                    results,
                                    closed,
                                    actions);
                        },
                        id)
                .stream()
                .findFirst()
                .orElseThrow(InspectionAccess::missing);
    }

    private boolean allDone(UUID check) {
        return db
                .query(
                        """
                select s.id,s.org_id,jsonb_array_length(t.items)=(select count(*) from inspection.special_record where subtask_id=s.id)
                from inspection.special_subtask s join inspection.special_check c on c.id=s.check_id
                join inspection.special_template t on t.id=c.template_id where s.check_id=?
                """,
                        (r, n) ->
                                r.getBoolean(3)
                                        && access.checker.canRead(
                                                SPECIAL, r.getObject(1, UUID.class))
                                        && access.scope(SPECIAL, true)
                                                .includes(r.getObject(2, UUID.class)),
                        check)
                .stream()
                .allMatch(Boolean::booleanValue);
    }

    public FieldResult close(UUID id, int version, UUID key) {
        var user = actor(false);
        access.require(ISSUE);
        var req = receipts.request(key, user, "special.close", id, version);
        db.queryForList(
                "select id from inspection.special_check where id=? for update", UUID.class, id);
        var rows =
                db.queryForList(
                        "select id from inspection.special_subtask where check_id=?",
                        UUID.class,
                        id);
        if (rows.isEmpty()) throw missing();
        var task = special(rows.getFirst(), user);
        if (req.replay() != null) return new FieldResult(id);
        if (!task.availableActions().contains("close")) throw ExecutionStore.stage();
        written(
                db.update(
                        """
                update inspection.special_check set version=version+1,closed_at=?,updated_at=?,updated_by=?
                where id=? and version=? and closed_at is null
                """,
                        access.now(),
                        access.now(),
                        user.userId(),
                        id,
                        version));
        finish(
                req,
                id,
                version + 1,
                SPECIAL,
                ISSUE,
                () -> {
                    if (!allDone(id)) throw missing();
                });
        return new FieldResult(id);
    }

    UUID finding(
            UserPrincipal user,
            EquipmentRef e,
            CheckItem item,
            String point,
            Severity severity,
            String source,
            String note,
            String value,
            List<UUID> photos,
            OffsetDateTime at,
            UUID op,
            String phenomenon) {
        access.require(AnomalyStore.REPORT);
        var target =
                new Target(
                        e.id(),
                        e.locationId(),
                        e.unitId(),
                        e.ownerOrgId(),
                        e.specialtyCode(),
                        e.domainCode());
        if (e.ownerOrgId() == null || !visibility.target(null, target, true)) throw missing();
        var f =
                new AnomalyIntake.Finding(
                        target,
                        e.classId(),
                        e.criticality(),
                        item,
                        point,
                        severity,
                        source,
                        user.deviceId() == null ? "WEB" : "APP",
                        phenomenon,
                        note,
                        value,
                        photos,
                        new Origin(
                                user.userId(),
                                user.personId(),
                                user.deviceId(),
                                op,
                                at,
                                access.now(),
                                false),
                        null,
                        null,
                        ResultLevel.valueOf(severity.name()),
                        null);
        var id = intake.accept(intake.prepare(f)).id();
        access.guard(
                user,
                AnomalyStore.REPORT,
                () -> visibility.require(anomalies.get(id, false), true));
        return id;
    }

    public FieldResult record(boolean mobile, UUID id, SpecialInput input, UUID key) {
        var user = actor(mobile);
        access.require(FieldAccess.EXECUTE);
        var r = receipts.request(key, user, "special.record", id, input);
        db.queryForList(
                "select id from inspection.special_subtask where id=? for update", UUID.class, id);
        var task = special(id, user);
        field.write(SPECIAL, id);
        if (!user.orgUnitId().equals(task.orgId())) throw missing();
        if (r.replay() != null) return new FieldResult(r.replay().id());
        if (task.version() != input.version()) throw changed();
        if (!task.availableActions().contains("record")) throw ExecutionStore.stage();
        if (input.seq() > task.items().size()
                || task.results().stream().anyMatch(v -> v.seq() == input.seq())) throw changed();
        FieldRules.result(input.result(), input.note());
        var at = ExecutionStore.micros(input.occurredAt());
        if (at.isAfter(access.now())
                || db.queryForList(
                                """
                select id from inspection.special_check where id=? and closed_at is null and created_at<=? for share
                """,
                                UUID.class,
                                task.checkId(),
                                at)
                        .isEmpty()) throw changed();
        if (task.checkpoint() != null) {
            field.scan();
            var tags =
                    db.queryForList(
                            """
                    select p.nfc_uid from inspection.checkpoint p join inspection.special_check c
                    on c.checkpoint_id=p.id and c.checkpoint_version=p.version where c.id=? and p.enabled for share of p
                    """,
                            String.class,
                            task.checkId());
            if (tags.size() != 1) throw changed();
            ExecutionRules.requireTag(tags.getFirst(), input.uid(), null, List.of());
        } else if (input.uid() != null) throw bad();
        var photoIds = evidence.verify(mobile, input.photos());
        UUID anomaly = null, machine = null;
        var annual =
                db.queryForList(
                        "select equipment_id from inspection.annual_equipment where check_id=?",
                        UUID.class,
                        task.checkId());
        if (!annual.isEmpty()) {
            machine = annual.getFirst();
            var annualEquipment = access.locks.lockEquipment(machine);
            if (!annualEquipment.classId().equals(task.scopeId())
                    || !annualEquipment.equipCode().equals(input.equipmentCode())) throw missing();
        }
        if ("ISSUE".equals(input.result())) {
            if (input.equipmentCode() == null || input.severity() == null) throw bad();
            var e =
                    access.equipment
                            .byCode(input.equipmentCode())
                            .orElseThrow(InspectionAccess::missing);
            if (!e.equals(access.equipment.get(e.id()))) throw changed();
            var locked = access.locks.lockEquipment(e.id());
            if (e.version() != locked.version()
                    || !("CLASS".equals(task.scopeKind())
                            ? task.scopeId().equals(e.classId())
                            : e.locationId() != null
                                    && locations.isUnder(e.locationId(), task.scopeId())))
                throw missing();
            machine = e.id();
            anomaly =
                    finding(
                            user,
                            e,
                            null,
                            null,
                            input.severity(),
                            "SPECIAL",
                            input.note(),
                            null,
                            photoIds,
                            at,
                            key,
                            null);
        } else evidence.bind(user.userId(), SPECIAL, id, photoIds);
        var result = ids.newId();
        written(
                db.update(
                        """
                insert into inspection.special_record(id,created_at,created_by,subtask_id,seq,result,note,person_id,
                    device_id,equipment_id,anomaly_id,occurred_at,scanned,photo_ids)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,cast(? as uuid[]))
                """,
                        result,
                        access.now(),
                        user.userId(),
                        id,
                        input.seq(),
                        input.result(),
                        input.note(),
                        user.personId(),
                        user.deviceId(),
                        machine,
                        anomaly,
                        at,
                        input.uid() != null,
                        photoIds.toArray(UUID[]::new)));
        written(
                db.update(
                        """
                update inspection.special_subtask set version=version+1,updated_at=?,updated_by=? where id=? and version=?
                """,
                        access.now(),
                        user.userId(),
                        id,
                        input.version()));
        finish(
                r,
                result,
                input.version() + 1,
                SPECIAL,
                FieldAccess.EXECUTE,
                () -> {
                    field.write(SPECIAL, id);
                    special(id, user);
                });
        return new FieldResult(result);
    }
}

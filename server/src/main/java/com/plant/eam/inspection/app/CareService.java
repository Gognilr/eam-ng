package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.FieldModel.*;
import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.FieldDesk.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import com.plant.eam.common.security.*;
import com.plant.eam.inspection.domain.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "特护以当前设备及机组范围双重过滤，记录仅依原受权机组读取，写入复核全组原版")
public class CareService {
    private static final int VALUE_SCALE = 6;
    private static final int VALUE_INTEGER_DIGITS = 12;

    private final FieldDesk desk;
    private final InspectionAccess access;
    private final CheckItemStore items;
    private final CheckCatalog catalog;
    private final PassiveWorkbook sheets;

    CareService(
            FieldDesk desk,
            InspectionAccess access,
            CheckItemStore items,
            CheckCatalog catalog,
            PassiveWorkbook sheets) {
        this.desk = desk;
        this.access = access;
        this.items = items;
        this.catalog = catalog;
        this.sheets = sheets;
    }

    private List<CheckItem> parameters(UUID equipment, String status) {
        return items.local(equipment).stream()
                .filter(
                        row -> {
                            var def = row.item();
                            return (def.layer() == Layer.CARE || def.layer() == Layer.CARE_JOINT)
                                    && CheckRules.applies(
                                            def.enabled(), def.applicableStates(), status);
                        })
                .toList();
    }

    private List<CareBatch> history(UUID id) {
        return desk.db.query(
                """
                select id,layer,person_id,occurred_at,created_at,source,readings from inspection.care_record
                where unit_id=? order by occurred_at desc,id desc
                """,
                (r, n) ->
                        new CareBatch(
                                r.getObject(1, UUID.class),
                                Layer.valueOf(r.getString(2)),
                                r.getObject(3, UUID.class),
                                r.getObject(4, OffsetDateTime.class),
                                r.getObject(5, OffsetDateTime.class),
                                r.getString(6),
                                Arrays.stream(
                                                desk.json.readValue(
                                                        r.getString(7), CareObservation[].class))
                                        .map(
                                                row ->
                                                        row.anomalyId() == null
                                                                        || desk.has(
                                                                                        AnomalyStore
                                                                                                .VIEW)
                                                                                && access.checker
                                                                                        .canRead(
                                                                                                AnomalyStore
                                                                                                        .DOC,
                                                                                                row
                                                                                                        .anomalyId())
                                                                ? row
                                                                : new CareObservation(
                                                                        row.original(),
                                                                        row.reading(),
                                                                        row.level(),
                                                                        null))
                                        .toList()),
                id);
    }

    private CareUnit get(UUID id, UserPrincipal user) {
        access.checker.requireRead(CARE, id);
        return desk
                .db
                .query(
                        "select version,equipment_id,owner_org_id,team from inspection.care_unit where id=?",
                        (r, n) -> {
                            var machine = access.equipment.get(r.getObject(2, UUID.class));
                            if (!r.getObject(3, UUID.class).equals(machine.ownerOrgId()))
                                throw missing();
                            var team =
                                    List.of(
                                            desk.json.readValue(
                                                    r.getString(4), CareMember[].class));
                            var actions = new ArrayList<String>();
                            boolean edit = desk.has(TEAM) && user.deviceId() == null;
                            boolean assigned =
                                    team.stream()
                                            .anyMatch(m -> m.personId().equals(user.personId()));
                            boolean record = desk.has(RECORD) && assigned;
                            if (!edit && !record) throw missing();
                            var rows = parameters(machine.id(), machine.useStatus());
                            if (access.scope(CARE, true).includes(machine.ownerOrgId())) {
                                if (edit) actions.add("team");
                                if (record)
                                    rows.stream()
                                            .map(item -> item.item().layer().name())
                                            .distinct()
                                            .forEach(actions::add);
                            }
                            return new CareUnit(
                                    id,
                                    r.getInt(1),
                                    choice(machine),
                                    edit && desk.has("sys:person:view")
                                            ? team.stream()
                                                    .filter(
                                                            m ->
                                                                    access.checker.canRead(
                                                                            "ORG_PERSON",
                                                                            m.personId()))
                                                    .toList()
                                            : List.of(),
                                    rows,
                                    catalog.options(),
                                    history(id),
                                    actions);
                        },
                        id)
                .stream()
                .findFirst()
                .orElseThrow(InspectionAccess::missing);
    }

    public InspectionDesk list(boolean mobile) {
        var user = desk.actor(mobile);
        var units = new ArrayList<CareUnit>();
        for (var id :
                desk.db.queryForList(
                        "select id from inspection.care_unit order by created_at desc",
                        UUID.class)) {
            try {
                units.add(get(id, user));
            } catch (BizException hidden) {
                /* 原设备或机组不可见 */
            }
        }
        if (desk.actor(mobile) != user) throw denied();
        return new InspectionDesk(
                !mobile && desk.has(TEAM) ? List.of("team") : List.of(),
                List.of(),
                List.of(),
                units);
    }

    private void team(CareTeamInput input) {
        access.require("sys:person:view");
        var roles = new HashSet<String>();
        for (var m : input.team()) {
            access.checker.requireRead("ORG_PERSON", m.personId());
            if (!"ACTIVE".equals(desk.org.person(m.personId()).status())) throw missing();
            roles.add(m.role());
        }
        if (!roles.equals(Set.of("MECH", "ELEC", "INST", "OPER", "MGMT"))
                || new HashSet<>(input.team()).size() != input.team().size()) throw bad();
    }

    public FieldResult save(CareTeamInput input, UUID key) {
        var user = desk.actor(false);
        access.require(TEAM);
        var req = desk.receipts.request(key, user, "care.team", input);
        var e =
                access.equipment
                        .byCode(input.equipmentCode())
                        .orElseThrow(InspectionAccess::missing);
        var locked = access.locks.lockEquipment(e.id());
        if (e.version() != locked.version()) throw changed();
        access.owner(CARE, e.ownerOrgId(), true);
        if (req.replay() != null) return new FieldResult(get(req.replay().id(), user).id());
        team(input);
        var found =
                desk.db.queryForList(
                        "select id from inspection.care_unit where equipment_id=? for update",
                        UUID.class,
                        e.id());
        var id = found.isEmpty() ? desk.ids.newId() : found.getFirst();
        var payload = desk.json.writeValueAsString(input.team());
        if (input.version() == null && found.isEmpty())
            written(
                    desk.db.update(
                            """
                insert into inspection.care_unit(id,created_at,created_by,equipment_id,owner_org_id,team)
                values(?,?,?,?,?,cast(? as jsonb))
                """,
                            id,
                            access.now(),
                            user.userId(),
                            e.id(),
                            e.ownerOrgId(),
                            payload));
        else {
            if (input.version() == null || found.isEmpty()) throw changed();
            desk.field.write(CARE, id);
            var prior = get(id, user);
            int count =
                    desk.db.queryForObject(
                            "select jsonb_array_length(team) from inspection.care_unit where id=?",
                            Integer.class,
                            id);
            if (prior.team().size() != count) throw missing();
            written(
                    desk.db.update(
                            """
                    update inspection.care_unit set team=cast(? as jsonb),updated_at=?,updated_by=?,version=version+1
                    where id=? and version=?
                    """,
                            payload,
                            access.now(),
                            user.userId(),
                            id,
                            input.version()));
        }
        desk.finish(
                req,
                id,
                input.version() == null ? 0 : input.version() + 1,
                CARE,
                TEAM,
                () -> {
                    desk.field.write(CARE, id);
                    team(input);
                    access.equipment.get(e.id());
                });
        return new FieldResult(id);
    }

    private record Slot(UUID item, String point) {}

    private ExecutionRules.Reading reading(CheckItem row, CareValue value) {
        var type = row.item().itemType();
        var text = value.value();
        if (type != CheckType.PHOTO && (text == null || text.isBlank())) throw bad();
        try {
            return new ExecutionRules.Reading(
                    desk.ids.newId(),
                    row.id(),
                    value.pointCode(),
                    type == CheckType.OBSERVE
                            ? "NORMAL".equals(text) ? "NORMAL" : "ABNORMAL"
                            : null,
                    type == CheckType.OBSERVE && !"NORMAL".equals(text) ? text : null,
                    type == CheckType.MEASURE ? new BigDecimal(text) : null,
                    type == CheckType.COUNT ? Integer.valueOf(text) : null,
                    type == CheckType.TEXT ? text : null,
                    value.photos().stream()
                            .map(p -> new ExecutionRules.Photo(p.fileId(), p.sha256()))
                            .toList());
        } catch (NumberFormatException invalid) {
            throw bad();
        }
    }

    private static final List<ImportColumn> COLUMNS =
            List.of(
                    new ImportColumn(
                            "refTag", "参考位号", ImportValueType.TEXT, true, null, null, "与参数表一致"),
                    new ImportColumn(
                            "value", "读数", ImportValueType.DECIMAL, true, null, null, "按检查项原单位填写"));

    public byte[] template() {
        desk.actor(false);
        access.require(RECORD);
        return sheets.template(COLUMNS, Map.of());
    }

    public List<CareImportRow> preview(UUID id, byte[] bytes) {
        var unit = get(id, desk.actor(false));
        if (!unit.availableActions().contains("CARE")) throw denied();
        var tags = new ArrayList<String>();
        for (var item : unit.items())
            if (item.item().layer() == Layer.CARE) {
                var def = item.item();
                if (def.refTag() == null
                        || def.itemType() != CheckType.MEASURE
                        || def.points().size() > 1) throw bad();
                tags.add(def.refTag());
            }
        var seen = new HashSet<String>();
        var result = new ArrayList<CareImportRow>();
        for (var r : sheets.read(bytes, COLUMNS)) {
            String tag = Objects.toString(r.values().get("refTag"), "").strip();
            String value = Objects.toString(r.values().get("value"), "");
            String error = !tags.contains(tag) ? "参考位号不在原表内" : !seen.add(tag) ? "位号重复" : null;
            try {
                var number = new BigDecimal(value);
                if (number.scale() > VALUE_SCALE
                        || (long) number.precision() - number.scale() > VALUE_INTEGER_DIGITS)
                    error = "超出检查项数值精度";
            } catch (NumberFormatException invalid) {
                error = "读数不是数值";
            }
            result.add(new CareImportRow(r.rowNumber(), tag, value, error));
        }
        for (var tag : tags)
            if (!seen.contains(tag)) result.add(new CareImportRow(0, tag, null, "缺少该位号"));
        if (result.stream().noneMatch(r -> r.error() != null))
            FieldRules.columns(tags, result.stream().map(CareImportRow::refTag).toList());
        return result;
    }

    public FieldResult record(boolean mobile, UUID id, CareInput body, UUID key) {
        var user = desk.actor(mobile);
        access.require(RECORD);
        var req = desk.receipts.request(key, user, "care.record", id, body);
        desk.db.queryForList(
                "select id from inspection.care_unit where id=? for update", UUID.class, id);
        desk.field.write(CARE, id);
        var unit = get(id, user);
        if (req.replay() != null) return new FieldResult(req.replay().id());
        if (!unit.availableActions().contains(body.layer().name())) throw ExecutionStore.stage();
        var e = access.locks.lockEquipment(unit.equipment().equipmentId());
        var at = ExecutionStore.micros(body.occurredAt());
        if (unit.version() != body.version()
                || e.version() != body.equipmentVersion()
                || at.isAfter(access.now())) throw changed();
        var expected = new HashMap<Slot, CheckItem>();
        for (var item : unit.items())
            if (item.item().layer() == body.layer()) {
                var def = item.item();
                catalog.validate(def, true);
                if (def.points().isEmpty()) expected.put(new Slot(item.id(), null), item);
                else
                    for (var point : def.points())
                        expected.put(new Slot(item.id(), point.code()), item);
            }
        var observations = new ArrayList<CareObservation>();
        var photos = new HashSet<UUID>();
        var batch = desk.ids.newId();
        for (var value : body.values()) {
            var item = expected.remove(new Slot(value.itemId(), value.pointCode()));
            if (item == null || item.version() != value.version()) throw changed();
            var row = reading(item, value);
            var level = ExecutionRules.level(item.item(), row, unit.options(), false);
            var files = desk.evidence.verify(mobile, value.photos());
            if (!Collections.disjoint(photos, files)) throw bad();
            photos.addAll(files);
            UUID anomaly = null;
            if (level != ResultLevel.NORMAL)
                anomaly =
                        desk.finding(
                                user,
                                e,
                                item,
                                value.pointCode(),
                                Severity.valueOf(level.name()),
                                body.layer().name(),
                                item.item().name(),
                                value.value(),
                                files,
                                at,
                                desk.ids.newId(),
                                row.phenomenonCode());
            else desk.evidence.bind(user.userId(), CARE, id, files);
            var saved =
                    new CareValue(
                            item.id(),
                            item.version(),
                            value.pointCode(),
                            value.value(),
                            files.stream()
                                    .map(
                                            file ->
                                                    new com.plant.eam.inspection.api.AnomalyModel
                                                            .AnomalyPhoto(file, null))
                                    .toList());
            observations.add(new CareObservation(item, saved, level, anomaly));
        }
        if (!expected.isEmpty()) throw bad();
        written(
                desk.db.update(
                        """
                insert into inspection.care_record(id,created_at,created_by,unit_id,unit_version,layer,person_id,device_id,
                    occurred_at,source,readings) values(?,?,?,?,?,?,?,?,?,?,cast(? as jsonb))
                """,
                        batch,
                        access.now(),
                        user.userId(),
                        id,
                        unit.version(),
                        body.layer().name(),
                        user.personId(),
                        user.deviceId(),
                        at,
                        mobile ? "APP" : "WEB",
                        desk.json.writeValueAsString(observations)));
        desk.finish(
                req,
                batch,
                0,
                CARE,
                RECORD,
                () -> {
                    desk.field.write(CARE, id);
                    var again = get(id, user);
                    if (!again.items().equals(unit.items())
                            || !again.equipment().equals(unit.equipment())
                            || !again.availableActions().contains(body.layer().name()))
                        throw changed();
                });
        return new FieldResult(batch);
    }
}

package com.plant.eam.inspection.app;

import com.plant.eam.asset.api.InspectionAssetApi;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.inspection.api.ConditionSeries;
import com.plant.eam.inspection.api.ExecutionModel.InspectionReading;
import com.plant.eam.inspection.api.FieldModel.CareMember;
import com.plant.eam.inspection.api.FieldModel.CareObservation;
import com.plant.eam.inspection.api.InspectionModel.*;
import com.plant.eam.inspection.api.PlanModel.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "夜间统计只取已提交原测量与同次安装，交互端另按原任务及设备逐件核对")
public class ForecastSeries implements ConditionSeries {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final InspectionAssetApi assets;
    private final InspectionTasks tasks;
    private final InspectionAccess access;
    private final FieldDesk field;
    private final CheckItemStore items;

    ForecastSeries(
            JdbcTemplate db,
            ObjectMapper json,
            InspectionAssetApi assets,
            InspectionTasks tasks,
            InspectionAccess access,
            FieldDesk field,
            CheckItemStore items) {
        this.db = db;
        this.json = json;
        this.assets = assets;
        this.tasks = tasks;
        this.access = access;
        this.field = field;
        this.items = items;
    }

    public boolean visible(Trace trace) {
        var actor = access.require(FieldAccess.RECORD);
        return access.checker.canRead(InspectionAccess.EQUIP, trace.key().equipment())
                && trace.samples().stream()
                        .map(Sample::taskId)
                        .filter(Objects::nonNull)
                        .distinct()
                        .allMatch(tasks::visible)
                && trace.samples().stream()
                        .map(Sample::careUnit)
                        .filter(Objects::nonNull)
                        .distinct()
                        .allMatch(unit -> field.visible(actor.userId(), FieldDesk.CARE, unit))
                && access.require(FieldAccess.RECORD) == actor;
    }

    public List<UUID> equipment(Instant from, Instant until) {
        return db.queryForList(
                """
                select distinct equipment_id from inspection.record
                where item_type='MEASURE' and record_at between ? and ? and task_id is not null
                union select u.equipment_id from inspection.care_record r join inspection.care_unit u on u.id=r.unit_id
                where r.occurred_at between ? and ? order by equipment_id
                """,
                UUID.class,
                from.atOffset(ZoneOffset.UTC),
                until.atOffset(ZoneOffset.UTC),
                from.atOffset(ZoneOffset.UTC),
                until.atOffset(ZoneOffset.UTC));
    }

    private record Point(UUID item, String point) {}

    private record Origin(InspectionReading reading, TaskEquipment machine, CheckItem check) {}

    private Origin origin(InspectionReading r, TaskSnapshot snap, boolean valid) {
        if (!valid
                || snap == null
                || r.timeSuspect()
                || r.valueNum() == null
                || r.itemVersion() == null
                || r.unitCode() == null
                || r.unitCode().isBlank()
                || !"APP".equals(r.source())
                || !Objects.equals(r.ownerOrgId(), snap.definition().ownerOrgId())) return null;
        var machine =
                snap.target().stops().stream()
                        .filter(stop -> stop.seq() == r.seq())
                        .flatMap(stop -> stop.equipment().stream())
                        .filter(m -> r.equipmentId().equals(m.machine().equipmentId()))
                        .findFirst()
                        .orElse(null);
        var check =
                snap.checks().stream()
                        .filter(
                                c ->
                                        r.equipmentId().equals(c.equipmentId())
                                                && c.skipReason() == null)
                        .flatMap(c -> c.items().stream())
                        .filter(c -> r.checkItemId().equals(c.id()))
                        .findFirst()
                        .orElse(null);
        if (machine == null
                || machine.installationId() == null
                || machine.locationId() == null
                || check == null
                || check.version() != r.itemVersion()) return null;
        var d = check.item();
        if (!d.enabled()
                || d.itemType() != CheckType.MEASURE
                || d.layer() != r.layer()
                || !r.itemCode().equals(d.code())
                || !r.unitCode().equals(d.unitCode())
                || d.alarmLow() == null && d.alarmHigh() == null
                || d.alarmLow() != null
                        && d.alarmHigh() != null
                        && d.alarmLow().compareTo(d.alarmHigh()) >= 0
                || (r.pointCode() == null
                        ? !d.points().isEmpty()
                        : d.points().stream().noneMatch(p -> r.pointCode().equals(p.code()))))
            return null;
        return new Origin(r, machine, check);
    }

    public boolean visibleForNotice(UUID actor, UUID person, Trace trace) {
        for (var sample : trace.samples()) {
            if (sample.careUnit() == null) {
                if (sample.taskId() == null
                        || !access.scopes.canReadForDelivery(actor, "INSP_TASK", sample.taskId()))
                    return false;
            } else {
                if (!access.scopes.canReadForDelivery(actor, FieldDesk.CARE, sample.careUnit()))
                    return false;
                if (access.permissions.has(actor, FieldDesk.TEAM)) continue;
                if (!access.permissions.has(actor, FieldDesk.RECORD)
                        || !db.query(
                                        """
                        select team from inspection.care_unit where id=? and equipment_id=? and owner_org_id=?
                        """,
                                        (r, n) ->
                                                Arrays.stream(
                                                                json.readValue(
                                                                        r.getString(1),
                                                                        CareMember[].class))
                                                        .anyMatch(m -> m.personId().equals(person)),
                                        sample.careUnit(),
                                        trace.key().equipment(),
                                        trace.owner())
                                .contains(true)) return false;
            }
        }
        return true;
    }

    private record Entry(Instant at, CheckItem item, Sample sample) {}

    static List<Sample> continuous(List<Sample> input) {
        var sorted = input.stream().sorted(Comparator.comparing(Sample::at)).toList();
        int start = 0;
        for (int i = 1; i < sorted.size(); i++)
            if (sorted.get(i).at().equals(sorted.get(i - 1).at())) start = i + 1;
        return List.copyOf(sorted.subList(start, sorted.size()));
    }

    private void care(
            InspectionAssetApi.Placement placement,
            OffsetDateTime start,
            OffsetDateTime end,
            Map<Point, List<Entry>> records) {
        db.query(
                """
                select r.id,r.unit_id,r.layer,r.occurred_at,r.created_at,r.readings
                from inspection.care_record r join inspection.care_unit u on u.id=r.unit_id
                where u.equipment_id=? and u.owner_org_id=? and r.occurred_at between ? and ? and r.created_at<=?
                  and r.source in ('APP','WEB') order by r.occurred_at,r.id
                """,
                r -> {
                    var at = r.getTimestamp(4).toInstant();
                    var received = r.getTimestamp(5).toInstant();
                    for (var o : json.readValue(r.getString(6), CareObservation[].class)) {
                        var item = o.original();
                        var d = item.item();
                        if (d.itemType() != CheckType.MEASURE) continue;
                        var reading = o.reading();
                        var point = new Point(item.id(), reading.pointCode());
                        Sample sample = null;
                        if (item.id().equals(reading.itemId())
                                && Objects.equals(item.version(), reading.version())
                                && d.enabled()
                                && d.layer().name().equals(r.getString(3))
                                && !at.isAfter(received)
                                && d.unitCode() != null
                                && !d.unitCode().isBlank()
                                && (d.alarmLow() != null || d.alarmHigh() != null)
                                && (d.alarmLow() == null
                                        || d.alarmHigh() == null
                                        || d.alarmLow().compareTo(d.alarmHigh()) < 0)
                                && (point.point() == null
                                        ? d.points().isEmpty()
                                        : d.points().stream()
                                                .anyMatch(p -> p.code().equals(point.point())))) {
                            try {
                                sample =
                                        new Sample(
                                                r.getObject(1, UUID.class),
                                                null,
                                                r.getObject(2, UUID.class),
                                                at,
                                                received,
                                                new java.math.BigDecimal(
                                                        Objects.toString(reading.value(), "")));
                            } catch (NumberFormatException invalid) {
                                /* 无效原值断开本测点 */
                            }
                        }
                        records.computeIfAbsent(point, k -> new ArrayList<>())
                                .add(new Entry(at, item, sample));
                    }
                },
                placement.machine().id(),
                placement.machine().owner(),
                start,
                end,
                end);
    }

    public List<Trace> series(UUID equipment, Instant from, Instant until) {
        var placement = assets.placement(equipment).orElse(null);
        if (placement == null
                || placement.machine().owner() == null
                || placement.machine().specialty() == null) return List.of();
        var ref = placement.machine();
        var start =
                (from.isAfter(placement.since()) ? from : placement.since())
                        .atOffset(ZoneOffset.UTC);
        var end = until.atOffset(ZoneOffset.UTC);
        var gaps = new HashMap<Point, Instant>();
        db.query(
                """
                select (m->>'checkItemId')::uuid,m->>'pointCode',max(t.window_end)
                from inspection.task t join inspection.assessment a on a.task_id=t.id
                cross join lateral jsonb_array_elements(a.missed_items) m
                where t.window_end between ? and ? and t.status<>'CANCELLED' and m->>'equipmentId'=?
                and not exists(select 1 from inspection.record_key k where k.task_id=t.id and k.equipment_id=?
                    and k.check_item_id=(m->>'checkItemId')::uuid and k.point_code is not distinct from (m->>'pointCode'))
                group by 1,2
                """,
                r -> {
                    gaps.put(
                            new Point(r.getObject(1, UUID.class), r.getString(2)),
                            r.getTimestamp(3).toInstant());
                },
                start,
                end,
                equipment.toString(),
                equipment);
        var records = new LinkedHashMap<Point, List<Entry>>();
        care(placement, start, end, records);
        db.query(
                """
                select r.*, t.snapshot as frozen,
                    (k.id is not null and e.op_id is not null and not e.time_suspect and not t.time_suspect
                     and t.status<>'CANCELLED' and (not t.risk_check or t.risk_measure_id is not null)) as trusted
                from inspection.record r join inspection.task t on t.id=r.task_id
                left join inspection.record_key k on k.id=r.id and k.record_at=r.record_at and k.task_id=r.task_id
                    and k.equipment_id=r.equipment_id and k.check_item_id=r.check_item_id and k.seq=r.seq
                    and k.point_code is not distinct from r.point_code
                left join inspection.execution e on e.op_id=r.op_id and e.task_id=r.task_id and e.seq=r.seq
                    and e.person_id=r.person_id and e.device_id=r.device_id and e.action='insp.record.submit'
                where r.equipment_id=? and r.item_type='MEASURE' and r.record_at between ? and ? and r.received_at<=?
                order by r.record_at,r.id
                """,
                r -> {
                    var reading = InspectionRecords.mapReading(r, 0);
                    var point = new Point(reading.checkItemId(), reading.pointCode());
                    var at = reading.recordAt().toInstant();
                    if (!at.isAfter(gaps.getOrDefault(point, Instant.MIN))) return;
                    var source =
                            origin(
                                    reading,
                                    json.readValue(r.getString("frozen"), TaskSnapshot.class),
                                    r.getBoolean("trusted"));
                    boolean match =
                            source != null
                                    && placement
                                            .installation()
                                            .equals(source.machine().installationId())
                                    && ref.equals(TaskMaterial.reference(source.machine()));
                    var sample =
                            match
                                    ? new Sample(
                                            reading.id(),
                                            reading.taskId(),
                                            null,
                                            at,
                                            reading.receivedAt().toInstant(),
                                            reading.valueNum())
                                    : null;
                    records.computeIfAbsent(point, k -> new ArrayList<>())
                            .add(new Entry(at, match ? source.check() : null, sample));
                },
                equipment,
                start,
                end,
                end);
        var results = new ArrayList<Trace>();
        var current = items.local(equipment);
        records.forEach(
                (point, entries) -> {
                    entries.sort(Comparator.comparing(Entry::at));
                    var check = entries.getLast().item();
                    if (check == null
                            || current.stream()
                                    .noneMatch(
                                            c ->
                                                    c.id().equals(check.id())
                                                            && c.version() == check.version()
                                                            && c.item().enabled()
                                                            && Objects.equals(
                                                                    c.item().unitCode(),
                                                                    check.item().unitCode())))
                        return;
                    var samples = new ArrayList<Sample>();
                    for (var entry : entries) {
                        if (!entry.at().isAfter(gaps.getOrDefault(point, Instant.MIN))
                                || entry.sample() == null
                                || !check.equals(entry.item())) samples.clear();
                        else samples.add(entry.sample());
                    }
                    var values = continuous(samples);
                    if (values.isEmpty()) return;
                    var d = check.item();
                    var key =
                            new Key(
                                    equipment,
                                    placement.installation(),
                                    point.item(),
                                    check.version(),
                                    d.code(),
                                    point.point(),
                                    d.unitCode());
                    results.add(
                            new Trace(
                                    key,
                                    ref.owner(),
                                    ref.unit(),
                                    ref.specialty(),
                                    ref.domain(),
                                    ref.location(),
                                    ref.code() + " · " + ref.name() + " · " + d.name(),
                                    d.alarmLow(),
                                    d.alarmHigh(),
                                    values));
                });
        return results;
    }
}

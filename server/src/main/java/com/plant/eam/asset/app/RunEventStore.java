package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.RunEventAccess.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.RuntimeTimeline;
import com.plant.eam.asset.domain.RuntimeTimeline.Point;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.lifecycle.api.ActionInfo;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@NoDataScope(reason = "B01 §3.5：仅供同包已核实物 READ/WRITE 的命令与查询，以及周期、日结内部按实物读取事实")
class RunEventStore {
    private final JdbcTemplate db;

    RunEventStore(JdbcTemplate db) {
        this.db = db;
    }

    record Row(
            UUID id,
            UUID equipmentId,
            int version,
            RunEventType type,
            OffsetDateTime at,
            RunEventSource source,
            String docType,
            UUID docId,
            OffsetDateTime deviceTime,
            OffsetDateTime created,
            String remark,
            boolean voided,
            String reason,
            OffsetDateTime updated) {
        RunEventView view(EquipmentRef parent, boolean writable, boolean review) {
            return new RunEventView(
                    id,
                    equipmentId,
                    parent.version(),
                    version,
                    type,
                    at,
                    source,
                    docType,
                    docId,
                    deviceTime,
                    created,
                    remark,
                    voided,
                    reason,
                    updated,
                    review,
                    writable && !voided
                            ? List.of(new ActionInfo("void", "作废", "保留原记录并重算运行时间", true))
                            : List.of());
        }

        RunEventRecorded event() {
            return new RunEventRecorded(equipmentId, id, type, at, voided, version);
        }
    }

    private Row row(ResultSet rs, int index) throws SQLException {
        return new Row(
                rs.getObject("id", UUID.class),
                rs.getObject("equipment_id", UUID.class),
                rs.getInt("version"),
                RunEventType.valueOf(rs.getString("event_type")),
                rs.getObject("occurred_at", OffsetDateTime.class),
                RunEventSource.valueOf(rs.getString("source")),
                rs.getString("source_doc_type"),
                rs.getObject("source_doc_id", UUID.class),
                rs.getObject("device_time", OffsetDateTime.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getString("remark"),
                rs.getBoolean("voided"),
                rs.getString("void_reason"),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    Row find(UUID equipmentId, UUID id) {
        return db
                .query(
                        "select * from asset.run_event where equipment_id=? and id=?",
                        this::row,
                        equipmentId,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(RunEventAccess::missing);
    }

    List<Row> page(UUID equipmentId, long offset, int size) {
        return db.query(
                """
                select * from asset.run_event where equipment_id=?
                order by voided asc, occurred_at desc, id desc limit ? offset ?
                """,
                this::row,
                equipmentId,
                size,
                offset);
    }

    long count(UUID equipmentId) {
        return db.queryForObject(
                "select count(*) from asset.run_event where equipment_id=?",
                Long.class,
                equipmentId);
    }

    RuntimeTimeline timeline(UUID equipmentId) {
        return RuntimeTimeline.of(
                db.query(
                        """
                select event_type, occurred_at from asset.run_event
                where equipment_id=? and not voided order by occurred_at
                """,
                        (r, n) ->
                                new Point(
                                        RunEventType.valueOf(r.getString(1)),
                                        r.getObject(2, OffsetDateTime.class).toInstant()),
                        equipmentId));
    }

    List<RuntimeView.RuntimeSegment> segments(
            UUID id, RuntimeTimeline line, Instant from, Instant to) {
        var originals = new HashMap<Instant, UUID>();
        db.query(
                "select occurred_at,id from asset.run_event where equipment_id=? and not voided",
                rs -> {
                    originals.put(
                            rs.getObject(1, OffsetDateTime.class).toInstant(),
                            rs.getObject(2, UUID.class));
                },
                id);
        return line.segments(from, to).stream()
                .map(
                        s ->
                                new RuntimeView.RuntimeSegment(
                                        originals.get(s.start()),
                                        utc(s.start()),
                                        originals.get(s.stop()),
                                        utc(s.stop()),
                                        originals.get(s.conflict()),
                                        utc(s.conflict()),
                                        utc(s.from()),
                                        utc(s.to())))
                .toList();
    }

    private static OffsetDateTime utc(Instant at) {
        return at == null ? null : at.atOffset(ZoneOffset.UTC);
    }

    boolean exists(UUID equipmentId) {
        return Boolean.TRUE.equals(
                db.queryForObject(
                        "select exists(select 1 from asset.equipment where id=?)",
                        Boolean.class,
                        equipmentId));
    }

    /** 锁内按人和请求号查两类操作。动作不同、内容不同或跨实物复用一律冲突。 */
    UUID replay(UUID actor, UUID key, String data, boolean cancel) {
        if (key == null) return null;
        db.query(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                rs -> {},
                "asset.run-event/" + actor + "/" + key);
        var ids =
                db.query(
                        """
                select id, false as cancelled, request_data=cast(? as jsonb) as same_content
                from asset.run_event where recorded_by=? and request_key=?
                union all
                select id, true, void_data=cast(? as jsonb)
                from asset.run_event where updated_by=? and void_key=?
                """,
                        (r, n) -> {
                            if (cancel != r.getBoolean(2) || !r.getBoolean(3)) throw conflict();
                            return r.getObject(1, UUID.class);
                        },
                        data,
                        actor,
                        key,
                        data,
                        actor,
                        key);
        if (ids.size() > 1) throw conflict();
        return ids.isEmpty() ? null : ids.getFirst();
    }

    UUID sourceReplay(RunEventCmd cmd, UUID actor, String data) {
        return db
                .query(
                        """
                select id, recorded_by, request_data=cast(? as jsonb)
                from asset.run_event where source=? and source_doc_type=? and source_doc_id=?
                    and source_action_id=? and equipment_id=?
                """,
                        (r, n) -> {
                            if (!actor.equals(r.getObject(2, UUID.class)) || !r.getBoolean(3))
                                throw conflict();
                            return r.getObject(1, UUID.class);
                        },
                        data,
                        cmd.source().name(),
                        cmd.sourceDocType(),
                        cmd.sourceDocId(),
                        cmd.sourceActionId(),
                        cmd.equipmentId())
                .stream()
                .findFirst()
                .orElse(null);
    }

    Row insert(UUID id, RunEventCmd cmd, UUID actor, OffsetDateTime now, UUID key, String data) {
        try {
            if (db.update(
                            """
                    insert into asset.run_event(id, created_at, created_by, equipment_id, event_type,
                        occurred_at, source, source_doc_type, source_doc_id, source_action_id,
                        recorded_by, device_time, remark, request_key, request_data)
                    values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,cast(? as jsonb))
                    """,
                            id,
                            now,
                            actor,
                            cmd.equipmentId(),
                            cmd.eventType().name(),
                            cmd.occurredAt(),
                            cmd.source().name(),
                            cmd.sourceDocType(),
                            cmd.sourceDocId(),
                            cmd.sourceActionId(),
                            actor,
                            cmd.deviceTime(),
                            cmd.remark(),
                            key,
                            key == null ? null : data)
                    != 1) throw conflict();
        } catch (DuplicateKeyException duplicate) {
            throw conflict();
        }
        return find(cmd.equipmentId(), id);
    }

    Row cancel(Row old, String reason, UUID actor, OffsetDateTime now, UUID key, String data) {
        try {
            if (db.update(
                            """
                    update asset.run_event set voided=true, void_reason=?, updated_by=?, updated_at=?,
                        version=version+1, void_key=?, void_data=cast(? as jsonb)
                    where id=? and equipment_id=? and version=? and not voided
                    """,
                            reason,
                            actor,
                            now,
                            key,
                            key == null ? null : data,
                            old.id(),
                            old.equipmentId(),
                            old.version())
                    != 1) throw conflict();
        } catch (DuplicateKeyException duplicate) {
            throw conflict();
        }
        return find(old.equipmentId(), old.id());
    }

    /** 事务内冻结实物、启停、汇总及本动作引出的状态履历。 */
    List<List<String>> snapshot(UUID id) {
        return List.of(
                db.queryForList(
                        "select to_jsonb(e)::text from asset.equipment e where id=?",
                        String.class,
                        id),
                db.queryForList(
                        "select to_jsonb(r)::text from asset.run_event r where equipment_id=? order by id",
                        String.class,
                        id),
                db.queryForList(
                        "select to_jsonb(d)::text from asset.runtime_daily d where equipment_id=? order by day",
                        String.class,
                        id),
                db.queryForList(
                        "select to_jsonb(h)::text from asset.equipment_event h where equipment_id=? and event_type='USE_STATUS' order by id",
                        String.class,
                        id));
    }
}

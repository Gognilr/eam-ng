package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.AnomalyModel.*;
import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.Ids;
import com.plant.eam.common.security.*;
import java.sql.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@NoDataScope(reason = "按已核异常或真实来源读取。面向用户的读写经 AnomalyAccess 核原范围、当前引用和动作")
class AnomalyStore {
    static final String DOC = "INSP_ANOMALY",
            VIEW = "inspection:anomaly:view",
            REPORT = "inspection:anomaly:report",
            HANDLE = "inspection:anomaly:handle";
    final JdbcTemplate db;
    final ObjectMapper json;
    final Ids ids;

    AnomalyStore(JdbcTemplate db, ObjectMapper json, Ids ids) {
        this.db = db;
        this.json = json;
        this.ids = ids;
    }

    record Target(
            UUID equipment, UUID location, UUID unit, UUID owner, String specialty, String domain) {
        DocumentScope scope() {
            return new DocumentScope(
                    Set.of(owner), specialty, domain, true, equipment != null, equipment != null);
        }
    }

    record State(
            UUID id,
            String no,
            int version,
            String status,
            Severity level,
            String source,
            Target target,
            UUID item,
            String name,
            String point,
            String phenomenon,
            String description,
            int count,
            OffsetDateTime first,
            OffsetDateTime last,
            OffsetDateTime received,
            UUID occurrence,
            String value,
            List<UUID> photos,
            OffsetDateTime deadline,
            boolean escalated,
            OffsetDateTime observed,
            OffsetDateTime until,
            boolean reminded,
            boolean dual,
            boolean requested,
            UUID handling,
            AnomalyPolicy policy) {}

    static UUID id(ResultSet r, String name) throws SQLException {
        return r.getObject(name, UUID.class);
    }

    static OffsetDateTime time(ResultSet r, String name) throws SQLException {
        return r.getObject(name, OffsetDateTime.class);
    }

    static List<UUID> photos(ResultSet r, String name) throws SQLException {
        return List.of((UUID[]) r.getArray(name).getArray());
    }

    State get(UUID key, boolean lock) {
        if (lock
                && db.queryForList(
                                "select id from inspection.anomaly where id=? for update",
                                UUID.class,
                                key)
                        .isEmpty()) throw missing();
        return db
                .query(
                        """
                select a.*,exists(select 1 from inspection.anomaly_branch b where b.anomaly_id=a.id
                    and b.active and b.request='TO_REPAIR' and b.target_id is null) as requested
                from inspection.anomaly a where a.id=?
                """,
                        (r, n) ->
                                new State(
                                        key,
                                        r.getString("doc_no"),
                                        r.getInt("version"),
                                        r.getString("status"),
                                        Severity.valueOf(r.getString("level")),
                                        r.getString("source"),
                                        new Target(
                                                id(r, "equipment_id"),
                                                id(r, "location_id"),
                                                id(r, "unit_id"),
                                                id(r, "owner_org_id"),
                                                r.getString("specialty_code"),
                                                r.getString("domain_code")),
                                        id(r, "check_item_id"),
                                        r.getString("item_name"),
                                        r.getString("point_code"),
                                        r.getString("phenomenon_code"),
                                        r.getString("description"),
                                        r.getInt("occurrence_count"),
                                        time(r, "first_found_at"),
                                        time(r, "last_found_at"),
                                        time(r, "latest_received_at"),
                                        id(r, "latest_occurrence_id"),
                                        r.getString("latest_value"),
                                        photos(r, "latest_photo_ids"),
                                        time(r, "handle_deadline"),
                                        r.getBoolean("escalated"),
                                        time(r, "observed_at"),
                                        time(r, "observe_until"),
                                        r.getBoolean("due_notified"),
                                        r.getBoolean("dual_branch"),
                                        r.getBoolean("requested"),
                                        id(r, "handling_doc_id"),
                                        json.readValue(
                                                r.getString("rule_versions"), AnomalyPolicy.class)),
                        key)
                .stream()
                .findFirst()
                .orElseThrow(InspectionAccess::missing);
    }

    // 与现场交点使用同一实物锁。无检查项的手工上报无稳定测点键，只按原操作防重。
    void serialize(UUID equipment) {
        if (equipment != null)
            db.queryForList(
                    "select pg_advisory_xact_lock(hashtextextended(cast(? as text),1))", equipment);
    }

    State open(UUID equipment, UUID item, String point) {
        if (equipment == null || item == null) return null;
        return db
                .queryForList(
                        """
                select id from inspection.anomaly where equipment_id=? and check_item_id=?
                  and coalesce(point_code,'')=coalesce(cast(? as varchar),'')
                  and status in ('PENDING','HANDLING','OBSERVING') for update
                """,
                        UUID.class,
                        equipment,
                        item,
                        point)
                .stream()
                .findFirst()
                .map(k -> get(k, false))
                .orElse(null);
    }

    record Origin(
            UUID user,
            UUID person,
            UUID device,
            UUID op,
            OffsetDateTime at,
            OffsetDateTime received,
            boolean suspect) {
        static Origin system(OffsetDateTime at, OffsetDateTime received) {
            return new Origin(null, null, null, null, at, received, false);
        }
    }

    void history(
            UUID key,
            int version,
            String action,
            String from,
            String to,
            Origin by,
            String comment,
            OffsetDateTime until,
            List<UUID> photos,
            UUID occurrence) {
        written(
                db.update(
                        """
                insert into inspection.anomaly_action(anomaly_id,version,action,from_status,to_status,actor_id,
                  person_id,device_id,op_id,acted_at,received_at,time_suspect,comment,observe_until,photo_ids,occurrence_id)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,cast(? as uuid[]),?)
                """,
                        key,
                        version,
                        action,
                        from,
                        to,
                        by.user(),
                        by.person(),
                        by.device(),
                        by.op(),
                        by.at(),
                        by.received(),
                        by.suspect(),
                        comment,
                        until,
                        photos.toArray(UUID[]::new),
                        occurrence));
    }

    List<AnomalyBranch> branches(UUID key) {
        return db.query(
                """
                select * from inspection.anomaly_branch where anomaly_id=? order by requested_at,id
                """,
                (r, n) ->
                        new AnomalyBranch(
                                id(r, "id"),
                                id(r, "occurrence_id"),
                                r.getString("target_type"),
                                r.getString("request"),
                                r.getString("stage"),
                                time(r, "requested_at"),
                                id(r, "target_id"),
                                r.getString("target_no"),
                                time(r, "linked_at"),
                                time(r, "state_at"),
                                r.getBoolean("active")),
                key);
    }

    void request(UUID key, UUID occurrence, String type, String action, Origin by) {
        // 人工确认或紧急升级续用当前草稿的唯一来源键，绝不覆盖已承接的工单。
        db.update(
                """
                insert into inspection.anomaly_branch(anomaly_id,occurrence_id,target_type,request,requested_at,
                        requested_by,stage) values(?,?,?,?,?,?,'PENDING_CONNECTION')
                on conflict(anomaly_id,target_type) where active do update
                    set request=excluded.request,requested_at=excluded.requested_at,
                        requested_by=excluded.requested_by,occurrence_id=excluded.occurrence_id
                where anomaly_branch.target_id is null and anomaly_branch.pending_wo_id is null and
                    ((anomaly_branch.request='DRAFT' and excluded.request='TO_REPAIR')
                    or (anomaly_branch.request in ('DRAFT','TO_REPAIR') and excluded.request='EMERGENCY'))
                """,
                key,
                occurrence,
                type,
                action,
                by.received(),
                by.user());
    }

    void retireUnsent(UUID key) {
        db.update(
                """
                update inspection.anomaly_branch set active=false,stage='SUPERSEDED'
                where anomaly_id=? and active and target_id is null and request='DRAFT'
                """,
                key);
    }
}

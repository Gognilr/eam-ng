package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.PlanModel.*;
import static com.plant.eam.inspection.app.ExecutionInput.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.domain.ExecutionRules.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.SyncOperationHandler.Operation;
import com.plant.eam.common.security.*;
import com.plant.eam.inspection.domain.InspectionErrors;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@NoDataScope(reason = "仅内部按任务原件读取，入口核 INSP_TASK 及逐对象范围。判漏任务仅按原窗口处理，所有写入持有任务锁")
class ExecutionStore {
    final JdbcTemplate db;
    final ObjectMapper json;

    ExecutionStore(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    record Point(
            UUID id,
            UUID checkpoint,
            int seq,
            String tag,
            String status,
            OffsetDateTime time,
            UUID person,
            UUID device,
            UUID actorId) {
        @Override
        public String toString() {
            return "巡检任务点";
        }

        boolean visited() {
            return "DONE".equals(status) || "NFC_ABNORMAL".equals(status);
        }

        boolean mine(UserPrincipal actor) {
            return visited()
                    && actor.userId().equals(actorId)
                    && actor.personId().equals(person)
                    && actor.deviceId().equals(device);
        }
    }

    record Task(
            UUID id,
            int planVersion,
            int version,
            String status,
            TaskSnapshot snapshot,
            OffsetDateTime start,
            OffsetDateTime end,
            OffsetDateTime started,
            UUID executor,
            boolean suspect,
            Map<Integer, Point> points,
            Set<Integer> submitted,
            OffsetDateTime latest) {
        PlanDefinition plan() {
            return snapshot.definition();
        }

        boolean open() {
            return "PENDING".equals(status)
                    || "IN_PROGRESS".equals(status)
                    || "MISSED".equals(status);
        }

        TaskStop stop(int seq) {
            return snapshot.target().stops().stream()
                    .filter(s -> s.seq() == seq)
                    .findFirst()
                    .orElseThrow(InspectionAccess::missing);
        }

        List<com.plant.eam.inspection.api.InspectionModel.CheckItem> items(UUID machine) {
            return snapshot.checks().stream()
                    .filter(c -> machine.equals(c.equipmentId()))
                    .findFirst()
                    .orElseThrow(InspectionAccess::missing)
                    .items();
        }
    }

    record Action(
            Task task,
            UserPrincipal actor,
            Operation op,
            ExecutionInput input,
            OffsetDateTime at,
            OffsetDateTime received,
            boolean suspect,
            Timing timing) {
        UUID id() {
            return op.opId();
        }

        Point point() {
            return task.points().get(input.seq());
        }

        TaskStop stop() {
            return task.stop(input.seq());
        }

        String code() {
            return op.operationCode();
        }
    }

    static BizException stage() {
        return new BizException(InspectionErrors.STAGE);
    }

    static OffsetDateTime micros(OffsetDateTime at) {
        return at.truncatedTo(ChronoUnit.MICROS);
    }

    Task load(UUID id, boolean lock) {
        return load(id, lock, false);
    }

    Task load(UUID id, boolean lock, boolean switching) {
        if (lock
                && db.queryForList(
                                """
                select id from inspection.task where id=? and (not risk_check or risk_measure_id is not null) and (target_kind='SWITCH')=? for update
                """,
                                UUID.class,
                                id,
                                switching)
                        .isEmpty()) throw missing();
        Map<Integer, Point> points = new LinkedHashMap<>();
        for (var p :
                db.query(
                        """
                select p.id,p.checkpoint_id,p.seq,p.nfc_uid,p.status,p.checkin_at,p.person_id,p.device_id,e.actor_id
                from inspection.task_point p left join inspection.execution e
                  on e.task_id=p.task_id and e.seq=p.seq and e.task_point_id=p.id
                  and e.action in ('insp.point.checkin','insp.nfc.abnormal')
                where p.task_id=? order by p.seq
                """,
                        (r, n) ->
                                new Point(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getInt(3),
                                        r.getString(4),
                                        r.getString(5),
                                        r.getObject(6, OffsetDateTime.class),
                                        r.getObject(7, UUID.class),
                                        r.getObject(8, UUID.class),
                                        r.getObject(9, UUID.class)),
                        id)) points.put(p.seq(), p);
        var submitted =
                Set.copyOf(
                        db.queryForList(
                                """
                select seq from inspection.execution where task_id=? and action='insp.record.submit'
                """,
                                Integer.class,
                                id));
        return db
                .query(
                        """
                select plan_version,version,status,snapshot,window_start,window_end,started_at,executor_id,time_suspect,
                (select max(device_time) from inspection.execution where task_id=t.id and not time_suspect)
                from inspection.task t where id=? and (not risk_check or risk_measure_id is not null) and (target_kind='SWITCH')=?
                """,
                        (r, n) ->
                                new Task(
                                        id,
                                        r.getInt(1),
                                        r.getInt(2),
                                        r.getString(3),
                                        json.readValue(r.getString(4), TaskSnapshot.class),
                                        r.getObject(5, OffsetDateTime.class),
                                        r.getObject(6, OffsetDateTime.class),
                                        r.getObject(7, OffsetDateTime.class),
                                        r.getObject(8, UUID.class),
                                        r.getBoolean(9),
                                        Map.copyOf(points),
                                        submitted,
                                        r.getObject(10, OffsetDateTime.class)),
                        id,
                        switching)
                .stream()
                .findFirst()
                .orElseThrow(InspectionAccess::missing);
    }

    void requirePoint(Task task, int seq, UUID pointId) {
        var stop = task.stop(seq);
        Point point = task.points().get(stop.seq());
        if (point == null) {
            if (pointId != null || stop.checkpointId() != null || task.plan().nfcRequired())
                throw missing();
            return;
        }
        if (!point.id().equals(pointId) || !point.checkpoint().equals(stop.checkpointId()))
            throw missing();
        if (db.queryForList(
                        """
                select c.id from inspection.checkpoint c join inspection.task_point p
                on p.checkpoint_id=c.id and p.checkpoint_version=c.version
                where c.id=? and c.version=? and c.enabled and c.location_id=? and c.owner_org_id=?
                and p.task_id=? and p.id=? and p.seq=? and c.nfc_uid is not distinct from p.nfc_uid
                for share of c,p
                """,
                        UUID.class,
                        stop.checkpointId(),
                        stop.checkpointVersion(),
                        stop.locationId(),
                        stop.ownerOrgId(),
                        task.id(),
                        point.id(),
                        seq)
                .isEmpty()) throw changed();
    }

    void append(Action a) {
        written(
                db.update(
                        """
                insert into inspection.execution(op_id,task_id,action,seq,task_point_id,actor_id,person_id,
                  device_id,device_time,received_at,time_suspect,timing,reason,photos)
                values (?,?,?,?,?,?,?,?,?,?,?,?,?,cast(? as jsonb))
                """,
                        a.id(),
                        a.task().id(),
                        a.code(),
                        a.input().seq(),
                        a.input().point(),
                        a.actor().userId(),
                        a.actor().personId(),
                        a.actor().deviceId(),
                        a.at(),
                        a.received(),
                        a.suspect(),
                        a.timing().name(),
                        a.input().reason(),
                        json.writeValueAsString(a.input().photos())));
    }

    void visit(Action a, boolean fast) {
        boolean scan = !SUBMIT.equals(a.code());
        written(
                db.update(
                        """
                update inspection.task_point set status=?,checkin_at=?,nfc_uid_read=?,person_id=?,device_id=?,
                    too_fast=?,updated_at=?,updated_by=?,version=version+1
                where id=? and task_id=? and seq=? and status in ('PENDING','MISSED') and checkin_at is null
                """,
                        DAMAGE.equals(a.code()) ? "NFC_ABNORMAL" : "DONE",
                        scan ? a.at() : null,
                        a.input().uid(),
                        a.actor().personId(),
                        a.actor().deviceId(),
                        fast,
                        a.received(),
                        a.actor().userId(),
                        a.point().id(),
                        a.task().id(),
                        a.input().seq()));
    }

    void progress(Action a, int additionalItems, int abnormal, int totalDelta, boolean suspicious) {
        var task = a.task();
        boolean firstVisit = a.point() != null && !a.point().visited();
        boolean identify = firstVisit || SUBMIT.equals(a.code()) && a.point() == null;
        written(
                db.update(
                        """
                update inspection.task set status=case when status='MISSED' then status else 'IN_PROGRESS' end,
                    started_at=coalesce(started_at,?),executor_id=coalesce(executor_id,?),
                    point_done=point_done+?,nfc_abnormal_count=nfc_abnormal_count+?,item_total=item_total+?,
                    item_done=item_done+?,abnormal_count=abnormal_count+?,suspicious=suspicious or ?,
                    time_suspect=time_suspect or ?,updated_at=?,updated_by=?,version=version+1
                where id=? and status in ('PENDING','IN_PROGRESS','MISSED') and (not risk_check or risk_measure_id is not null)
                """,
                        a.at(),
                        identify ? a.actor().personId() : null,
                        firstVisit ? 1 : 0,
                        DAMAGE.equals(a.code()) ? 1 : 0,
                        totalDelta,
                        additionalItems,
                        abnormal,
                        suspicious || a.suspect(),
                        a.suspect(),
                        a.received(),
                        a.actor().userId(),
                        task.id()));
    }
}

package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.*;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.maint.app.WorkOrderService.*;
import com.plant.eam.maint.spi.WorkEvidence;
import com.plant.eam.maint.spi.WorkEvidence.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.spare.api.SideStockApi;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
class WorkExecution {
    private static final int RATING_COUNT = 4; // B04 验收记录字段数
    // B04 §5 验收评分的字段取值域。
    private static final int BEST_SCORE = 5;

    static boolean validRatings(List<Integer> ratings) {
        return ratings != null
                && ratings.size() == RATING_COUNT
                && ratings.stream().allMatch(n -> n != null && n >= 1 && n <= BEST_SCORE);
    }

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final List<WorkEvidence> evidence;
    private final EquipmentBusinessWriteApi assets;
    private final EquipmentArchiveApi archive;
    private final RuleEngine rules;
    private final DataScopeChecker access;
    private final SideStockApi stock;
    private final WorkQuality quality;

    WorkExecution(
            JdbcTemplate db,
            ObjectMapper json,
            List<WorkEvidence> evidence,
            EquipmentBusinessWriteApi assets,
            EquipmentArchiveApi archive,
            RuleEngine rules,
            DataScopeChecker access,
            SideStockApi stock,
            WorkQuality quality) {
        this.quality = quality;
        this.db = db;
        this.json = json;
        this.evidence = List.copyOf(evidence);
        this.assets = assets;
        this.archive = archive;
        this.rules = rules;
        this.access = access;
        this.stock = stock;
    }

    // Q-663 同一判定用于预览与事务内办理，办理时不沿用预览的设备状态。
    private boolean ready(State r, boolean resuming) {
        String status = archive.get(r.device()).useStatus();
        return resuming
                ? "UNDER_REPAIR".equals(status)
                : Set.of("STANDBY", "IDLE", "UNDER_REPAIR").contains(status);
    }

    String blocked(State r, List<String> actions) {
        if (r.status().equals("PREPARING") && !actions.contains("start"))
            return ready(r, false) ? "尚未核实开工资格和许可依据，请联系执行负责人。" : "请先核实原设备状态，运行中的设备须先登记停机。";
        if (r.status().equals("SUSPENDED") && !actions.contains("resume"))
            return ready(r, true) ? "已暂停，恢复须重新核实本次作业依据。" : "原设备当前不在检修中，请核实后再恢复。";
        if (r.status().equals("IN_PROGRESS") && !actions.contains("complete")) return "完工依据待核实。";
        return null;
    }

    private Optional<Proof> proof(State r, UserPrincipal u, String action) {
        return proof(r, u, action, null);
    }

    private Optional<Proof> proof(State r, UserPrincipal u, String action, WorkCommand command) {
        if ("complete".equals(action)
                && Boolean.TRUE.equals(
                        db.queryForObject(
                                """
            select exists(select 1 from maint.wo_outsource where wo_id=? and status not in ('RETURNED','REJECTED','CANCELLED'))
            """,
                                Boolean.class,
                                r.id()))) return Optional.empty();
        if (evidence.size() != 1) return Optional.empty();
        return evidence.getFirst()
                .verified(
                        new Check(
                                r.id(),
                                r.device(),
                                u.userId(),
                                r.version(),
                                action,
                                r.pins().get("MAINT_ACCEPT"),
                                command == null ? null : json.valueToTree(command)))
                .filter(p -> p.id() != null);
    }

    boolean matchesPhoto(State r, UserPrincipal u, WorkCommand command, UUID photo) {
        return photo != null
                && proof(r, u, "complete", command)
                        .filter(p -> photo.equals(p.photo()) && p.sources().containsKey("PHOTO"))
                        .isPresent();
    }

    private record Finished(
            UUID id,
            UUID actor,
            WorkCommand command,
            Proof proof,
            boolean feedback,
            int level,
            int total) {}

    // B04 §5.4 只认当前版本及完整的动作链，游离反馈不能作为验收前置。
    private Optional<Finished> last(State r) {
        return db
                .query(
                        """
          select x.id,x.actor,x.command::text,x.proof::text,f.id is not null,
            greatest(1,w.version-x.version),
            greatest(1,(select count(*) from maint.wo_acceptance_level where completion_id=x.id))
          from maint.work_order w join maint.wo_acceptance_round a on a.wo_id=w.id
          join maint.wo_execution x on x.id=a.completion_id and x.wo_id=w.id and x.action='complete'
          join maint.wo_action c on c.wo_id=w.id and c.version=x.version and c.actor=x.actor
            and c.action=x.action and c.details=x.command and c.to_state=w.status
          left join maint.wo_execution f on f.wo_id=w.id and f.version=x.version+1
            and f.completion_id=x.id and f.action='feedback'
          left join maint.wo_action l on l.wo_id=w.id and l.version=f.version and l.actor=f.actor
            and l.action=f.action and l.details=f.command and l.from_state=w.status and l.to_state=w.status
          where w.id=? and w.version=? and w.status='PENDING_ACCEPTANCE'
            and x.actor=w.executor_id and x.proof is not null and a.rule_id::text=w.pinned->>'MAINT_ACCEPT'
            and a.round_no=(select max(round_no) from maint.wo_acceptance_round where wo_id=w.id)
            and ((w.version=x.version and f.id is null) or
                 (w.version>=f.version and l.id is not null and f.proof is not null and f.actor<>x.actor
                    and w.version-f.version=(select count(*) from maint.wo_acceptance_result b
                      join maint.wo_execution v on v.id=b.execution_id and v.wo_id=w.id and v.completion_id=x.id
                      join maint.wo_action k on k.wo_id=w.id and k.version=v.version and k.actor=v.actor
                        and k.action=v.action and k.details=v.command and k.from_state=w.status and k.to_state=w.status
                      where b.completion_id=x.id and b.wo_id=w.id and b.wo_version=v.version
                        and v.action='accept' and v.version=f.version+b.level_no and v.version<=w.version
                        and v.proof->>'signature'=b.signature_id::text)))
          """,
                        (rs, n) ->
                                new Finished(
                                        rs.getObject(1, UUID.class),
                                        rs.getObject(2, UUID.class),
                                        json.readValue(rs.getString(3), WorkCommand.class),
                                        json.readValue(rs.getString(4), Proof.class),
                                        rs.getBoolean(5),
                                        rs.getInt(6),
                                        rs.getInt(7)),
                        r.id(),
                        r.version())
                .stream()
                .findFirst();
    }

    void offer(
            State r,
            UserPrincipal u,
            List<String> actions,
            boolean worker,
            boolean local,
            boolean online) {
        if (r.status().equals("PREPARING")
                && worker
                && (u.deviceId() == null || online)
                && ready(r, false)
                && proof(r, u, "start").isPresent()) actions.add("start");
        if (r.status().equals("IN_PROGRESS") && worker) {
            actions.add("suspend");
            actions.add("log");
            if (proof(r, u, "complete").isPresent()) actions.add("complete");
        }
        if (worker
                && r.status().equals("SUSPENDED")
                && (u.deviceId() == null || online)
                && ready(r, true)
                && proof(r, u, "resume").isPresent()) actions.add("resume");
        if (r.status().equals("PENDING_ACCEPTANCE") && !u.userId().equals(r.worker())) {
            var finished = last(r).orElse(null);
            if (finished == null || finished.level > finished.total) return;
            if (!finished.feedback) {
                if (local && proof(r, u, "feedback").isPresent()) actions.add("feedback");
            } else {
                if (proof(r, u, "accept").isPresent()) actions.add("accept");
                if (proof(r, u, "accept-fail").isPresent()) actions.add("accept-fail");
            }
        }
    }

    boolean replay(State r, UserPrincipal u, WorkCommand c) {
        return r.status().equals("CLOSED")
                && r.version() == c.version() + 1
                && Boolean.TRUE.equals(
                        db.queryForObject(
                                "select exists(select 1 from maint.wo_execution where wo_id=? and version=? and action='accept' and actor=? and command=?::jsonb)",
                                Boolean.class,
                                r.id(),
                                r.version(),
                                u.userId(),
                                json.writeValueAsString(c)));
    }

    private void asset(State r, UUID id, WriteKind kind, Map<String, Object> data) {
        var payload = json.valueToTree(data);
        db.update(
                "insert into maint.wo_asset_source(action_id,equipment_id,kind,payload) values(?,?,?,?::jsonb)",
                id,
                r.device(),
                kind.name(),
                payload.toString());
        var req = new Request("WO", r.id(), id, r.device(), kind, payload);
        switch (kind) {
            case USE_STATUS -> assets.setUseStatus(req);
            case TECH_STATUS -> assets.setTechStatus(req);
            case EVENT -> assets.recordEvent(req);
            default -> throw bad();
        }
    }

    private UUID consume(
            State r, Proof proof, UserPrincipal u, OffsetDateTime now, UUID completion) {
        if (proof.materials() == null
                || proof.actualCost() == null
                || proof.actualCost().signum() < 0
                || proof.downtimeMinutes() == null
                || proof.downtimeMinutes() < 0
                || proof.photo() == null) throw missing("完工照片、实耗、费用或停机依据");
        String no =
                db.queryForObject(
                        "select doc_no from maint.work_order where id=?", String.class, r.id());
        for (var m :
                proof.materials().stream().sorted(Comparator.comparing(Material::item)).toList()) {
            UUID txn =
                    stock.post(
                            r.id(),
                            no,
                            new SideStockApi.Change(
                                    m.change(),
                                    m.line(),
                                    m.store(),
                                    m.item(),
                                    m.quantity(),
                                    m.original()));
            if (m.original() == null) {
                db.update(
                        """
 insert into maint.wo_side_posting(created_at,created_by,updated_at,updated_by,wo_id,line_id,txn_id)
 select ?,?,?,?,wo_id,id,? from maint.wo_side_line where wo_id=? and id=? and change_id=?
 on conflict(line_id) do nothing
 """,
                        now,
                        u.userId(),
                        now,
                        u.userId(),
                        txn,
                        r.id(),
                        m.line(),
                        m.change());
            }
        }
        var device = archive.get(r.device());
        Map<String, Object> facts =
                new HashMap<>(
                        Map.of(
                                "wo.type",
                                r.type(),
                                "wo.source",
                                r.source(),
                                "wo.priority",
                                r.priority(),
                                "wo.ownerOrgId",
                                r.owner(),
                                "wo.actCostTotal",
                                proof.actualCost(),
                                "equipment.specialtyCode",
                                r.specialty(),
                                "equipment.specialEquipment",
                                device.specialEquipment()));
        if (device.criticality() != null) facts.put("equipment.criticality", device.criticality());
        if (r.amount() != null) facts.put("wo.estCostTotal", r.amount());
        if (r.mode() != null) facts.put("wo.repairMode", r.mode());
        if (r.shutdown() != null) facts.put("wo.needShutdown", r.shutdown());
        var stage =
                rules.evaluateAndLog(
                        "MAINT_STAGE", r.pins().get("MAINT_STAGE"), new Facts(facts), "WO", r.id());
        if (!Boolean.TRUE.equals(stage.outputs().get("ACCEPTANCE"))) throw missing("当前仅接须验收的普通单");
        var levels =
                rules.evaluateAndLog(
                                "MAINT_ACCEPT",
                                r.pins().get("MAINT_ACCEPT"),
                                new Facts(facts),
                                "WO",
                                r.id())
                        .outputs()
                        .get("levels");
        if (!(levels instanceof List<?> list) || list.isEmpty()) throw missing("验收规则层级");
        for (var item : list) {
            if (!(item instanceof Map<?, ?> level)
                    || !(level.get("name") instanceof String name)
                    || name.isBlank()
                    || !(level.get("signatureRequired") instanceof Boolean))
                throw missing("验收级名称和签认要求");
        }
        db.update(
                """
 insert into maint.wo_acceptance_round(created_at,created_by,updated_at,updated_by,wo_id,round_no,completion_id,rule_id,level_snapshot)
 select ?,?,?,?,?,count(*),?,?,?::jsonb from maint.wo_execution where wo_id=? and action='accept-fail' and version<=?
 """,
                now,
                u.userId(),
                now,
                u.userId(),
                r.id(),
                completion,
                r.pins().get("MAINT_ACCEPT"),
                json.writeValueAsString(list.getFirst()),
                r.id(),
                r.version());
        int ordinal = 0;
        for (var item : list)
            db.update(
                    """
                insert into maint.wo_acceptance_level(completion_id,level_no,snapshot) values(?,?,?::jsonb)
                """,
                    completion,
                    ++ordinal,
                    json.writeValueAsString(item));
        return device.classId();
    }

    // Q-652 迟传仍按再次故障发生时刻查原实物。不能用当前位号、提交时间或当前规则替代。
    private void recordCompletion(State r, UUID classId, String part, OffsetDateTime now) {
        var type =
                db.queryForMap(
                        "select failure_counted,wo_type_code from maint.work_order where id=?",
                        r.id());
        UUID previous = null;
        if (Boolean.TRUE.equals(type.get("failure_counted"))) {
            var decision =
                    rules.evaluateAndLog(
                                    "MAINT_REWORK",
                                    r.pins().get("MAINT_REWORK"),
                                    new Facts(
                                            Map.of(
                                                    "wo.type",
                                                    type.get("wo_type_code"),
                                                    "equipment.classId",
                                                    classId)),
                                    "WO",
                                    r.id())
                            .outputs();
            if (!(decision.get("reworkDays") instanceof Number days)
                    || days.longValue() < 0
                    || days.longValue() > Integer.MAX_VALUE
                    || days.doubleValue() != days.longValue()
                    || !(decision.get("samePartRequired") instanceof Boolean samePart))
                throw missing("返修规则");
            var ids =
                    db.queryForList(
                            """
                    select id from maint.work_order
                    where equipment_id=? and id<>? and status='CLOSED' and failure_counted
                      and closed_at between ? and ? and (not ? or fault_part_name=?)
                    order by closed_at desc,id desc limit 1
                    """,
                            UUID.class,
                            r.device(),
                            r.id(),
                            r.occurrence().minusDays(days.longValue()),
                            r.occurrence(),
                            samePart,
                            part);
            if (!ids.isEmpty()) {
                previous = ids.getFirst();
                access.requireRead("WO", previous);
            }
        }
        if (db.update(
                        """
                update maint.work_order set completed_at=?,fault_part_name=?,rework=?,rework_of_wo_id=?
                where id=? and version=? and status='IN_PROGRESS'
                """,
                        now,
                        part,
                        previous != null,
                        previous,
                        r.id(),
                        r.version())
                != 1) throw stale();
    }

    String perform(
            State r,
            UserPrincipal u,
            String action,
            WorkCommand c,
            OffsetDateTime now,
            boolean online) {
        access.requireWrite("WO", r.id());
        var p =
                action.equals("log")
                        ? null
                        : proof(r, u, action, c).orElseThrow(() -> missing("本次办理依据"));
        if (Set.of("log", "feedback", "accept-fail", "accept").contains(action)
                && blank(c.reason())) throw bad();
        Finished finished =
                r.status().equals("PENDING_ACCEPTANCE")
                        ? last(r).orElseThrow(() -> missing("本轮完工和反馈原件"))
                        : null;
        if (finished != null && finished.actor.equals(u.userId())) throw denied();
        if (finished != null
                && (action.equals("accept") || action.equals("accept-fail"))
                && !finished.feedback) throw missing("本轮属地反馈");
        if (action.equals("accept") && !validRatings(p.ratings())) throw missing("验收四项评分");
        UUID id =
                db.queryForObject(
                        """
 insert into maint.wo_execution(wo_id,version,actor,acted_at,action,command,proof,completion_id)
 values(?,?,?,?,?,?::jsonb,?::jsonb,?) returning id
 """,
                        UUID.class,
                        r.id(),
                        r.version() + 1,
                        u.userId(),
                        now,
                        action,
                        json.writeValueAsString(c),
                        p == null ? null : json.writeValueAsString(p),
                        finished == null ? null : finished.id);
        if (Set.of("accept", "accept-fail").contains(action)) {
            if (p.signature() == null
                    || finished == null
                    || !finished.feedback
                    || finished.level > finished.total) throw missing("本级原始签认");
            if (p.sources().containsKey("SIGN_OFF")) {
                db.queryForList(
                        "select pg_advisory_xact_lock(hashtextextended(cast(? as text),5))",
                        p.signature());
                if (Boolean.TRUE.equals(
                        db.queryForObject(
                                "select exists(select 1 from maint.wo_acceptance_result where signature_id=?)",
                                Boolean.class,
                                p.signature()))) throw missing("该签名已用于其他验收结论");
            }
            // Q-665 历史单级已留首级快照，只引用原件，不能用新规则补写。
            if (finished.total == 1)
                db.update(
                        """
                    insert into maint.wo_acceptance_level(completion_id,level_no,snapshot)
                    select completion_id,1,level_snapshot from maint.wo_acceptance_round
                    where completion_id=? and wo_id=? on conflict do nothing
                    """,
                        finished.id,
                        r.id());
            db.update(
                    """
                    insert into maint.wo_acceptance_result(execution_id,wo_id,wo_version,completion_id,level_no,signature_id)
                    values(?,?,?,?,?,?)
                    """,
                    id,
                    r.id(),
                    r.version() + 1,
                    finished.id,
                    finished.level,
                    p.signature());
        }
        switch (action) {
            case "start" -> {
                if (u.deviceId() != null && !online) throw denied();
                if (!ready(r, false)) throw missing("请先核实停机及设备状态");
                asset(
                        r,
                        id,
                        WriteKind.USE_STATUS,
                        Map.of("status", "UNDER_REPAIR", "reason", "维修开工"));
                return "IN_PROGRESS";
            }
            case "resume" -> {
                if (u.deviceId() != null && !online) throw denied();
                if (!ready(r, true)) throw missing("设备检修状态");
                return "IN_PROGRESS";
            }
            case "log", "feedback" -> {
                return r.status();
            }
            case "complete" -> {
                var record = c.record();
                if (record == null
                        || blank(record.part())
                        || blank(record.mode())
                        || blank(record.cause())
                        || blank(record.measure())
                        || !Set.of("FULL", "TEMPORARY")
                                .contains(Objects.toString(record.repairResult(), ""))
                        || !Set.of("GOOD", "DEFECTIVE", "BAD")
                                .contains(Objects.toString(record.techStatus(), ""))) throw bad();
                db.update(
                        """
                        insert into maint.wo_completion_fact(completion_id,action_id)
                        select ?,id from maint.wo_action where wo_id=? and version<=?
                          and action in ('issue','use','reverse-use','handover','return-stock','replace-part','cost','outsource','qc')
                        """,
                        id,
                        r.id(),
                        r.version());
                quality.freeze(r, id, p);
                recordCompletion(r, consume(r, p, u, now, id), record.part().strip(), now);
                asset(
                        r,
                        id,
                        WriteKind.TECH_STATUS,
                        Map.of("status", record.techStatus(), "reason", "维修完工技术状况"));
                return "PENDING_ACCEPTANCE";
            }
            case "accept-fail" -> {
                if (p.signature() == null) throw missing("验收签名");
                return "IN_PROGRESS";
            }
            case "accept" -> {
                if (p.signature() == null || finished == null || !finished.feedback)
                    throw missing("原维修记录、属地反馈及验收签名");
                if (finished.level < finished.total) return "PENDING_ACCEPTANCE";
                var info = finished.command.record();
                asset(
                        r,
                        id,
                        WriteKind.EVENT,
                        Map.of(
                                "eventType",
                                Set.of("PM", "PLANNED").contains(r.type()) ? "PM" : "REPAIR",
                                "occurredAt",
                                now.toString(),
                                "title",
                                Set.of("PM", "PLANNED").contains(r.type()) ? "维护验收关闭" : "故障维修验收关闭",
                                "description",
                                info.measure(),
                                "attrs",
                                Map.of(
                                        "record",
                                        info,
                                        "completionId",
                                        finished.id,
                                        "installationId",
                                        r.hist(),
                                        "downtimeMinutes",
                                        finished.proof.downtimeMinutes(),
                                        "cost",
                                        finished.proof.actualCost())));
                closeOrder(r, finished, u.userId(), now);
                return "CLOSED";
            }
            default -> throw bad();
        }
    }

    // B04 §4.2、§5.9 只有最终验收通过的完工原件可以沉淀为候选，退料不推断为换件。
    private void closeOrder(State r, Finished finished, UUID actor, OffsetDateTime now) {
        var counted =
                db.query(
                        """
            update maint.work_order set closed_at=?,response_on_time=(taken_at<=response_due_at),
            finish_on_time=(completed_at<=finish_due_at)
            where id=? and version=? and status='PENDING_ACCEPTANCE'
            returning failure_counted is true
            """,
                        (rs, n) -> rs.getBoolean(1),
                        now,
                        r.id(),
                        r.version());
        if (counted.size() != 1) throw stale();
        var info = finished.command.record();
        if (!counted.getFirst() || blank(info.measure())) return;
        var device = archive.get(r.device());
        if (db.update(
                        """
            insert into maint.fault_case(created_at,created_by,updated_at,updated_by,
              source_wo_id,source_wo_no,completion_id,equipment_id,class_id,title,phenomenon,cause,measure,photo_ids)
            select ?,?,?,?,w.id,w.doc_no,x.id,w.equipment_id,?,left(w.symptom,200),w.symptom,?,?,array[?]::uuid[]
            from maint.work_order w join maint.wo_execution x on x.wo_id=w.id
            where w.id=? and w.equipment_id=? and x.id=? and x.action='complete'
            """,
                        now,
                        actor,
                        now,
                        actor,
                        device.classId(),
                        info.cause(),
                        info.measure(),
                        finished.proof.photo(),
                        r.id(),
                        r.device(),
                        finished.id)
                != 1) throw stale();
    }
}

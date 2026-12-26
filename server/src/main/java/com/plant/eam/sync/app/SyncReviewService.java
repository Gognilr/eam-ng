package com.plant.eam.sync.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SyncReviewService {
    private static final int LIST_LIMIT = 100;
    private static final int EVIDENCE_COLUMN_SIZE = 500;
    private final JdbcTemplate db;
    private final SyncOperationLogRepository logs;
    private final SyncProviderRegistry providers;
    private final Clock clock;

    public SyncReviewService(
            JdbcTemplate db,
            SyncOperationLogRepository logs,
            SyncProviderRegistry providers,
            Clock clock) {
        this.db = db;
        this.logs = logs;
        this.providers = providers;
        this.clock = clock;
    }

    public enum Finding {
        APPLIED,
        REJECTED,
        RETRY
    }

    public record SyncReviewInput(Integer version, Finding decision, String evidence) {}

    public record SyncReviewView(
            UUID id,
            UUID opId,
            String operation,
            UUID entityId,
            OffsetDateTime receivedAt,
            int version,
            String proposed,
            String evidence,
            List<String> availableActions) {}

    private record Entry(
            UUID id,
            UUID opId,
            UUID owner,
            String kind,
            String operation,
            UUID entity,
            OffsetDateTime received,
            UUID proposer,
            String decision,
            String evidence,
            UUID device,
            String digest) {}

    private UserPrincipal current() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal actor)
                || actor.deviceId() != null) throw hidden();
        return actor;
    }

    private static BizException hidden() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private static BizException stale() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private Optional<SyncReviewView> visible(Entry row, UserPrincipal actor) {
        UUID uid = actor.userId();
        if (row.owner.equals(uid)) return Optional.empty();
        boolean propose = row.proposer == null;
        String action = propose ? "propose" : "confirm";
        if (uid.equals(row.proposer)
                || actor.getAuthorities().stream()
                        .noneMatch(a -> a.getAuthority().equals("sync:review:" + action)))
            return Optional.empty();
        try {
            if (!providers
                    .operation(row.operation, row.kind)
                    .handler()
                    .mayReview(uid, row.entity, row.opId)) return Optional.empty();
        } catch (BizException denied) {
            return Optional.empty();
        }
        return Optional.of(
                new SyncReviewView(
                        row.id,
                        row.opId,
                        row.operation,
                        row.entity,
                        row.received,
                        propose ? 0 : 1,
                        row.decision,
                        row.evidence,
                        List.of(action)));
    }

    private List<Entry> pending(UUID attempt, UUID op) {
        return db.query(
                """
          select a.id,a.op_id,a.user_id,a.device_kind,a.op_type,a.entity_id,a.received_at,r.actor_id,r.decision,r.evidence,a.device_id,a.request_sha256
          from sys.syn_op_attempt a left join sys.syn_op_review r on r.attempt_id=a.id and r.stage='PROPOSE'
          where (?::uuid is null or a.id=?) and (?::uuid is null or a.op_id=?)
            and not exists(select 1 from sys.syn_op_log l where l.op_id=a.op_id)
            and not exists(select 1 from sys.syn_op_review x where x.attempt_id=a.id and x.stage in ('ROLLBACK','CONFIRM'))
          order by a.received_at,a.id
          """,
                (rs, n) ->
                        new Entry(
                                rs.getObject(1, UUID.class),
                                rs.getObject(2, UUID.class),
                                rs.getObject(3, UUID.class),
                                rs.getString(4),
                                rs.getString(5),
                                rs.getObject(6, UUID.class),
                                rs.getObject(7, OffsetDateTime.class),
                                rs.getObject(8, UUID.class),
                                rs.getString(9),
                                rs.getString(10),
                                rs.getObject(11, UUID.class),
                                rs.getString(12)),
                attempt,
                attempt,
                op,
                op);
    }

    @Transactional
    public List<SyncReviewView> list(UUID opId) {
        var actor = current();
        var items = new ArrayList<SyncReviewView>();
        for (var e : pending(null, opId)) {
            if (visible(e, actor).isEmpty()) continue;
            // 处理中不能被当作无人办理的待核项，跳过正在占用的操作。
            if (!Boolean.TRUE.equals(
                    db.queryForObject(
                            "select pg_try_advisory_xact_lock(hashtextextended(?,0))",
                            Boolean.class,
                            e.opId.toString()))) continue;
            pending(e.id, e.opId).stream()
                    .findFirst()
                    .flatMap(latest -> visible(latest, actor))
                    .ifPresent(items::add);
            if (items.size() == LIST_LIMIT) break;
        }
        return items;
    }

    @Transactional
    public void act(UUID id, SyncReviewInput input, boolean confirm) {
        var actor = current();
        if (input == null
                || input.version == null
                || input.decision == null
                || input.evidence == null
                || input.evidence.isBlank()
                || input.evidence.length() > EVIDENCE_COLUMN_SIZE)
            throw new BizException(CommonErrors.VALIDATION_FAILED);
        var initial = pending(id, null).stream().findFirst().orElseThrow(SyncReviewService::hidden);
        if (visible(initial, actor).isEmpty()) throw hidden();
        logs.lock(initial.opId);
        var row = pending(id, null).stream().findFirst().orElseThrow(SyncReviewService::stale);
        var view = visible(row, actor).orElseThrow(SyncReviewService::hidden);
        if (!view.availableActions.contains(confirm ? "confirm" : "propose")
                || view.version != input.version
                || (confirm && !input.decision.name().equals(view.proposed))) throw stale();
        var handler = providers.operation(row.operation, row.kind).handler();
        if (handler instanceof com.plant.eam.common.module.BusinessReceiptHandler source
                && !source.proves(
                        actor.userId(),
                        row.entity,
                        row.opId,
                        row.owner,
                        row.device,
                        row.digest,
                        input.decision.name())) throw stale();
        db.update(
                "insert into sys.syn_op_review(attempt_id,stage,actor_id,decision,evidence,recorded_at) values(?,?,?,?,?,?)",
                id,
                confirm ? "CONFIRM" : "PROPOSE",
                actor.userId(),
                input.decision.name(),
                input.evidence.strip(),
                OffsetDateTime.now(clock));
        if (confirm && input.decision != Finding.RETRY) {
            int rows =
                    db.update(
                            """
                insert into sys.syn_op_log(op_id,device_id,user_id,request_sha256,op_type,entity_id,device_seq,auth_method,device_time,received_at,status,code,message,time_suspect)
                select op_id,device_id,user_id,request_sha256,op_type,entity_id,device_seq,auth_method,device_time,received_at,?,null,?,time_suspect
                from sys.syn_op_attempt where id=?
                """,
                            input.decision.name(),
                            input.decision == Finding.APPLIED ? "已核实原操作生效" : "已核实原操作被拒绝",
                            id);
            if (rows != 1) throw stale();
        }
        if (visible(row, current()).isEmpty()) throw hidden();
    }
}

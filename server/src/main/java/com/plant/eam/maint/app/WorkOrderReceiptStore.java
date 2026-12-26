package com.plant.eam.maint.app;

import com.plant.eam.authz.api.*;
import com.plant.eam.common.module.*;
import com.plant.eam.common.module.SyncOperationHandler.Operation;
import com.plant.eam.common.security.UserPrincipal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

@Component
class WorkOrderReceiptStore {
    private final JdbcTemplate db;
    private final Clock clock;
    private final DataScopeChecker access;
    private final PermissionApi permissions;

    WorkOrderReceiptStore(
            JdbcTemplate db, Clock clock, DataScopeChecker access, PermissionApi permissions) {
        this.db = db;
        this.clock = clock;
        this.access = access;
        this.permissions = permissions;
    }

    private record Proof(
            UUID uid,
            UUID device,
            UUID wo,
            UUID asset,
            UUID place,
            String digest,
            String action,
            UUID actor) {}

    private Optional<Proof> read(String type, UUID entity, UUID opId) {
        return db
                .query(
                        """
 select r.user_id,r.device_id,r.wo_id,r.equipment_id,w.location_id,r.request_sha256,a.action,a.actor
 from maint.sync_receipt r join maint.work_order w on w.id=r.wo_id and w.equipment_id=r.equipment_id
 join maint.wo_action a on a.wo_id=w.id and a.version=r.action_version
 where r.op_id=? and r.op_type=? and r.entity_id=? and w.version>=r.action_version
 """,
                        (rs, n) ->
                                new Proof(
                                        rs.getObject(1, UUID.class),
                                        rs.getObject(2, UUID.class),
                                        rs.getObject(3, UUID.class),
                                        rs.getObject(4, UUID.class),
                                        rs.getObject(5, UUID.class),
                                        rs.getString(6),
                                        rs.getString(7),
                                        rs.getObject(8, UUID.class)),
                        opId,
                        type,
                        entity)
                .stream()
                .findFirst();
    }

    private boolean visible(Proof proof) {
        return access.canRead("WO", proof.wo)
                && access.canRead("EQUIPMENT", proof.asset)
                && access.canRead("ASSET_LOCATION", proof.place);
    }

    boolean available(SyncExecutionContext ctx, Operation op, String permission) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal u)
                || !u.userId().equals(ctx.userId())
                || !ctx.deviceId().equals(u.deviceId())
                || !Objects.equals(u.personId(), ctx.personId())
                || !Objects.equals(u.orgUnitId(), ctx.orgUnitId())
                || "OFFLINE_PIN".equals(ctx.loginType())
                || op.entityId() == null) return false;
        if (!permissions.has(u.userId(), permission)
                || !permissions.has(u.userId(), "maint:wo:view")
                || !permissions.has(u.userId(), "asset:equipment:view")
                || !permissions.has(u.userId(), "asset:location:view")) return false;
        return read(op.operationCode(), op.entityId(), op.opId())
                .map(p -> u.userId().equals(p.uid) && u.deviceId().equals(p.device) && visible(p))
                .orElse(true);
    }

    boolean review(UUID reviewer, String type, UUID entity, UUID opId) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null
                && auth.isAuthenticated()
                && auth.getPrincipal() instanceof UserPrincipal u
                && reviewer.equals(u.userId())
                && u.deviceId() == null
                && permissions.has(reviewer, "maint:wo:view")
                && permissions.has(reviewer, "asset:equipment:view")
                && permissions.has(reviewer, "asset:location:view")
                && read(type, entity, opId)
                        .filter(p -> !reviewer.equals(p.uid) && visible(p))
                        .isPresent();
    }

    boolean proves(
            UUID reviewer,
            String type,
            UUID entity,
            UUID opId,
            UUID owner,
            UUID device,
            String digest,
            String decision,
            String action) {
        return "APPLIED".equals(decision)
                && review(reviewer, type, entity, opId)
                && read(type, entity, opId)
                        .filter(
                                p ->
                                        p.uid.equals(owner)
                                                && p.actor.equals(owner)
                                                && p.device.equals(device)
                                                && p.digest.equals(digest)
                                                && p.action.equals(action))
                        .isPresent();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void save(
            SyncExecutionContext ctx, Operation op, String digest, WorkOrderService.WorkView work) {
        // Q-648 附件只引用已核实的工单完工原件。动作与回执之间若有变化则共同回滚。
        if (!op.fileIds().isEmpty()
                && (!"maint.wo.complete".equals(op.operationCode())
                        || op.fileIds().size() != 1
                        || !work.id().equals(op.entityId())
                        || !Boolean.TRUE.equals(
                                db.queryForObject(
                                        """
                 select exists(select 1 from maint.wo_execution
                 where wo_id=? and version=? and actor=? and action='complete'
                 and proof->>'photo'=? and proof->'sources'->'PHOTO'->>'id' is not null)
                 """,
                                        Boolean.class,
                                        work.id(),
                                        work.version(),
                                        ctx.userId(),
                                        op.fileIds().getFirst().toString()))))
            throw WorkOrderService.bad();
        access.requireRead("WO", work.id());
        db.update(
                """
 insert into maint.sync_receipt(op_id,user_id,device_id,op_type,request_sha256,entity_id,equipment_id,wo_id,action_version,file_ids,created_at)
 values(?,?,?,?,?,?,?,?,?,?::uuid[],?)
 """,
                op.opId(),
                ctx.userId(),
                ctx.deviceId(),
                op.operationCode(),
                digest,
                op.entityId(),
                work.equipmentId(),
                work.id(),
                work.version(),
                op.fileIds().toArray(UUID[]::new),
                OffsetDateTime.now(clock));
    }

    boolean readable(UUID id) {
        if (id == null || !access.canRead("WO", id)) return false;
        var rows =
                db.query(
                        "select equipment_id,location_id from maint.work_order where id=?",
                        (rs, n) ->
                                access.canRead("EQUIPMENT", rs.getObject(1, UUID.class))
                                        && access.canRead(
                                                "ASSET_LOCATION", rs.getObject(2, UUID.class)),
                        id);
        return rows.size() == 1 && rows.getFirst();
    }

    boolean sameOrder(UUID wo, UUID prior, SyncExecutionContext context) {
        return Boolean.TRUE.equals(
                db.queryForObject(
                        "select exists(select 1 from maint.sync_receipt where op_id=? and wo_id=? and user_id=? and device_id=?)",
                        Boolean.class,
                        prior,
                        wo,
                        context.userId(),
                        context.deviceId()));
    }

    boolean lock(UUID id) {
        return readable(id)
                && db.queryForList(
                                        "select id from maint.work_order where id=? for update",
                                        UUID.class,
                                        id)
                                .size()
                        == 1
                && readable(id);
    }
}

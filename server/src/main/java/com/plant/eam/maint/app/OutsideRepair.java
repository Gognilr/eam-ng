package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.contractor.api.MaterialPassApi;
import com.plant.eam.contractor.api.MaterialPassApi.*;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.OrgQueryApi;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import tools.jackson.databind.ObjectMapper;

/** 原件与业务回执在门卫事务内固定。授权写回由后台逐个事务处理，不能借用门卫登录。 */
@org.springframework.stereotype.Service
@NoDataScope(reason = "受权工单读取，后台重读原工单、责任人、设备写范围和出入登记原件")
class OutsideRepair {
    private final JdbcTemplate db;
    private final MaterialPassApi passes;
    private final EquipmentOccurrenceApi installations;
    private final RepairIdentityApi identity;
    private final ObjectProvider<EquipmentBusinessWriteApi> assets;
    private final UserQueryApi users;
    private final OrgQueryApi organization;
    private final UserScopeApi scopes;
    private final WorkOrderScope orders;
    private final PermissionApi rights;
    private final NotifyApi notify;
    private final ObjectMapper json;
    private final Clock clock;
    private final TransactionTemplate tx;

    OutsideRepair(
            JdbcTemplate db,
            MaterialPassApi passes,
            EquipmentOccurrenceApi installations,
            RepairIdentityApi identity,
            ObjectProvider<EquipmentBusinessWriteApi> assets,
            UserQueryApi users,
            OrgQueryApi org,
            UserScopeApi scopes,
            WorkOrderScope orders,
            PermissionApi rights,
            NotifyApi notify,
            ObjectMapper json,
            Clock clock,
            TransactionTemplate tx) {
        this.db = db;
        this.passes = passes;
        this.installations = installations;
        this.identity = identity;
        this.assets = assets;
        this.users = users;
        this.organization = org;
        this.scopes = scopes;
        this.orders = orders;
        this.rights = rights;
        this.notify = notify;
        this.json = json;
        this.clock = clock;
        this.tx = tx;
    }

    boolean available(UUID wo) {
        return !db.queryForObject(
                "select exists(select 1 from maint.wo_outsource where wo_id=? and status not in ('RETURNED','CANCELLED','REJECTED'))",
                Boolean.class,
                wo);
    }

    List<ExecutionDesk.RepairProgress> progress(UUID wo) {
        var today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai")));
        return db.query(
                """
            select pass_id,status,expected_back,return_check from maint.wo_outsource where wo_id=? order by id
            """,
                (r, n) ->
                        new ExecutionDesk.RepairProgress(
                                r.getObject(1, UUID.class),
                                r.getString(2),
                                r.getObject(3, LocalDate.class),
                                Set.of("OUT", "OUT_PENDING").contains(r.getString(2))
                                        && today.isAfter(r.getObject(3, LocalDate.class)),
                                r.getString(4)),
                wo);
    }

    void create(
            State state,
            UUID action,
            UUID user,
            ExecutionDesk.SentRepair fact,
            OffsetDateTime now) {
        var match = installations.require(state.device(), state.place(), now);
        if (!match.installationId().equals(state.hist())
                || !"UNDER_REPAIR".equals(match.useStatus())
                || !available(state.id())) throw stale();
        var number =
                db.queryForObject(
                        "select doc_no from maint.work_order where id=?", String.class, state.id());
        var pass =
                passes.createForOutsourceRepair(
                        new Repair(
                                state.id(),
                                number,
                                action,
                                state.device(),
                                match.code(),
                                state.hist(),
                                state.owner(),
                                state.specialty(),
                                fact.companyId(),
                                fact.company(),
                                fact.content(),
                                fact.accessories(),
                                fact.expectedBack(),
                                fact.photoId(),
                                user));
        db.update(
                """
            insert into maint.wo_outsource(wo_id,action_id,equipment_id,installation_id,company_id,expected_back,pass_id,status,created_by)
            values(?,?,?,?,?,?,?,'REGISTERED',?)
            """,
                state.id(),
                action,
                state.device(),
                state.hist(),
                fact.companyId(),
                fact.expectedBack(),
                pass,
                user);
    }

    @org.springframework.context.event.EventListener
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void crossing(Crossing event) {
        if (!passes.original(event.moveId()).equals(event)) throw stale();
        var found =
                db.queryForList(
                        """
            select * from maint.wo_outsource where wo_id=? and pass_id=? and action_id=? and equipment_id=? and installation_id=?
            and company_id=? for update
            """,
                        event.workOrderId(),
                        event.passId(),
                        event.actionId(),
                        event.equipmentId(),
                        event.installationId(),
                        event.companyId());
        if (found.size() != 1) throw stale();
        var row = found.getFirst();
        if (db.queryForObject(
                "select exists(select 1 from maint.wo_outsource_receipt where move_id=?)",
                Boolean.class,
                event.moveId())) return;
        boolean out = event.direction().equals("OUT");
        if (!(out ? "REGISTERED" : "OUT").equals(row.get("status"))) throw stale();
        db.update(
                """
            insert into maint.wo_outsource_receipt(outsource_id,move_id,direction,occurred_at,created_by)
            values(?,?,?,?,?)
            """,
                row.get("id"),
                event.moveId(),
                event.direction(),
                event.occurredAt(),
                event.guard());
        db.update(
                "update maint.wo_outsource set status=?,version=version+1,updated_at=? where id=?",
                out ? "OUT_PENDING" : "BACK_PENDING",
                OffsetDateTime.now(clock),
                row.get("id"));
    }

    @org.springframework.context.event.EventListener
    public void stopped(MaterialPassApi.Stopped event) {
        if (passes.stopped(event.passId(), event.status()))
            db.update(
                    "update maint.wo_outsource set status=?,version=version+1,updated_at=? where pass_id=? and status='REGISTERED'",
                    event.status(),
                    OffsetDateTime.now(clock),
                    event.passId());
    }

    private record Execution(UUID receipt, Request request) implements TransactionSynchronization {}

    private Request request(UUID id, Crossing event, boolean status) {
        boolean out = event.direction().equals("OUT");
        return new Request(
                "WO",
                event.workOrderId(),
                status ? id : event.moveId(),
                event.equipmentId(),
                status ? WriteKind.USE_STATUS : WriteKind.EVENT,
                json.valueToTree(
                        status
                                ? Map.of(
                                        "reason",
                                        out ? "出入登记核实原机出厂" : "出入登记核实原机返厂",
                                        "status",
                                        out ? "OUTSOURCED" : "STANDBY")
                                : Map.of(
                                        "title",
                                        out ? "外修出厂" : "外修返厂",
                                        "eventType",
                                        out ? "OUTSOURCE_OUT" : "OUTSOURCE_BACK",
                                        "occurredAt",
                                        event.occurredAt().toString(),
                                        "attrs",
                                        Map.of("pass", event.passId(), "move", event.moveId()))));
    }

    Authorization verify(Request req) {
        var task =
                TransactionSynchronizationManager.getSynchronizations().stream()
                        .filter(Execution.class::isInstance)
                        .map(Execution.class::cast)
                        .filter(t -> t.request().equals(req))
                        .findFirst()
                        .orElseThrow(WorkOrderService::denied);
        var row =
                db.queryForMap(
                        """
            select w.doc_no,w.executor_id,w.exec_org_id,x.move_id from maint.wo_outsource_receipt x
            join maint.wo_outsource o on o.id=x.outsource_id join maint.work_order w on w.id=o.wo_id
            join maint.wo_action a on a.id=o.action_id and a.wo_id=w.id and a.action='outsource'
            where x.id=? and w.id=? and w.equipment_id=o.equipment_id and w.installation_id=o.installation_id
                and a.actor=w.executor_id and a.actor=o.created_by and w.status in ('IN_PROGRESS','SUSPENDED')
                and w.repair_mode<>'OUTSOURCE' and exists(select 1 from maint.exec_unit u where u.enabled
                    and u.org_id=w.exec_org_id and u.specialty_code=w.specialty_code)
            """,
                        task.receipt(),
                        req.docId());
        var event = passes.original((UUID) row.get("move_id"));
        UUID actor = (UUID) row.get("executor_id");
        var user =
                users.user(actor)
                        .filter(u -> u.active() && u.personId() != null)
                        .orElseThrow(WorkOrderService::denied);
        var person = organization.person(user.personId());
        if (!req.equals(request(task.receipt(), event, req.kind() == WriteKind.USE_STATUS))
                || !"ACTIVE".equals(organization.unit((UUID) row.get("exec_org_id")).status())
                || !"ACTIVE".equals(person.status())
                || !organization.currentPostOrgUnitIds(person.id()).contains(row.get("exec_org_id"))
                || !rights.has(actor, "maint:wo:view")
                || !rights.has(actor, "maint:wo:execute")
                || !scopes.scopeOf(actor, "WO", true)
                        .includesDocument(
                                req.docId(),
                                orders.scopeOf(req.docId()).orElseThrow(WorkOrderService::denied),
                                true)) throw denied();
        return new Authorization(
                req, actor, person.name(), (String) row.get("doc_no"), task.receipt());
    }

    private void apply(UUID id, boolean status) {
        var rows =
                db.queryForList(
                        """
            select x.*,o.created_by responsible from maint.wo_outsource_receipt x join maint.wo_outsource o on o.id=x.outsource_id
            join maint.work_order w on w.id=o.wo_id where x.id=? and x.applied_at is null for update of x,o,w
            """,
                        id);
        if (rows.isEmpty()) return;
        var row = rows.getFirst();
        if (status != (row.get("status_at") == null)) return;
        var event = passes.original((UUID) row.get("move_id"));
        boolean out = event.direction().equals("OUT");
        String before = out ? "UNDER_REPAIR" : "OUTSOURCED", after = out ? "OUTSOURCED" : "STANDBY";
        if (!identity.matches(
                (UUID) row.get("responsible"),
                event.equipmentId(),
                event.installationId(),
                event.serial(),
                status ? before : after)) throw stale();
        var req = request(id, event, status);
        TransactionSynchronizationManager.registerSynchronization(new Execution(id, req));
        if (status) {
            assets.getObject().setUseStatus(req);
            db.update(
                    "update maint.wo_outsource_receipt set status_at=?,version=version+1 where id=?",
                    OffsetDateTime.now(clock),
                    id);
        } else {
            assets.getObject().recordEvent(req);
            db.update(
                    "update maint.wo_outsource_receipt set applied_at=?,version=version+1 where id=?",
                    OffsetDateTime.now(clock),
                    id);
            db.update(
                    """
                update maint.wo_outsource set status=?,updated_at=?,version=version+1,returned_at=?,return_check=? where id=?
                """,
                    out ? "OUT" : "RETURNED",
                    OffsetDateTime.now(clock),
                    out ? null : event.occurredAt(),
                    out ? null : "原设备及附件已核对",
                    row.get("outsource_id"));
        }
    }

    @org.springframework.scheduling.annotation.Scheduled(
            cron = "0 0 8 * * *",
            zone = "Asia/Shanghai")
    @Transactional
    public void remind() {
        for (var row :
                db.queryForList(
                        """
            update maint.wo_outsource set reminded_at=?,version=version+1
            where status in ('OUT_PENDING','OUT') and expected_back<? and reminded_at is null returning wo_id,created_by
            """,
                        OffsetDateTime.now(clock),
                        LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai"))))) {
            notify.publish(
                    new NotifyCommand(
                            (UUID) row.get("created_by"),
                            "maint.outsource.overdue",
                            "WARNING",
                            "外修设备逾期未返",
                            "请核对原工单和放行回执。",
                            "WO",
                            (UUID) row.get("wo_id")));
        }
    }

    @org.springframework.scheduling.annotation.Scheduled(cron = "0 * * * * *")
    public void reconcile() {
        for (var id :
                db.queryForList(
                        "select id from maint.wo_outsource_receipt where applied_at is null order by id",
                        UUID.class)) {
            try {
                tx.executeWithoutResult(t -> apply(id, true));
                tx.executeWithoutResult(t -> apply(id, false));
            } catch (com.plant.eam.common.api.BizException failure) {
                // 无法证明原件或实时写权时，保留原回执与待对账状态。
                org.slf4j.LoggerFactory.getLogger(OutsideRepair.class)
                        .warn("外修回执待复核，错误码 {}", failure.code());
            }
        }
    }
}

package com.plant.eam.maint.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.ProjectTransfer;
import com.plant.eam.lifecycle.spi.ProjectTransfer.Source;
import com.plant.eam.maint.api.ProjectExecutionApi;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProjectOrders implements ProjectExecutionApi, ProjectTransfer.Sender {
    private static final int COMPLETE_PERCENT = 100;

    private final JdbcTemplate db;
    private final WorkOrderService orders;
    private final EquipmentOccurrenceApi locations;
    private final Clock clock;
    private final PermissionApi rights;
    private final DataScopeChecker access;
    private final ObjectMapper json;

    public ProjectOrders(
            JdbcTemplate db,
            @Lazy WorkOrderService orders,
            EquipmentOccurrenceApi locations,
            Clock clock,
            PermissionApi rights,
            DataScopeChecker access,
            ObjectMapper json) {
        this.db = db;
        this.orders = orders;
        this.locations = locations;
        this.clock = clock;
        this.rights = rights;
        this.access = access;
        this.json = json;
    }

    public String sourceType() {
        return "WO";
    }

    public Source original(UUID id, int version) {
        var u = orders.actor();
        var w = orders.load(id, true);
        if (w.version() != version || !orders.actions(u, w, false).contains("to-project"))
            throw WorkOrderService.stale();
        return new Source(
                "WO",
                id,
                version,
                w.device(),
                w.place(),
                db.queryForObject(
                        "select symptom from maint.work_order where id=?", String.class, id),
                w.amount());
    }

    public UUID create(UUID project, UUID item, UUID equipment, UUID location, String description) {
        access.requireWrite("PROJECT", project);
        var now = OffsetDateTime.now(clock);
        var match = locations.require(equipment, location, now);
        var row =
                orders.create(
                        new WorkOrderService.FaultReport(
                                equipment, location, match.installationId(), now, description),
                        "PROJECT",
                        "PROJECT",
                        null);
        db.update(
                "insert into maint.project_order(wo_id,project_id,subitem_id,created_at,created_by) values(?,?,?,?,?)",
                row.id(),
                project,
                item,
                now,
                orders.actor().userId());
        return row.id();
    }

    public Work read(UUID id) {
        var u = orders.actor();
        var r = orders.load(id, false);
        if (!rights.has(u.userId(), "maint:wo:view")) throw WorkOrderService.absent();
        boolean money = rights.has(u.userId(), "maint:wo:cost");
        List<Cost> costs =
                money
                        ? db.query(
                                "select id,details from maint.wo_action where wo_id=? and action='cost' order by version",
                                (q, n) -> {
                                    var c =
                                            json.readValue(
                                                    q.getString(2), WorkCosts.ActualCost.class);
                                    return new Cost(
                                            q.getObject(1, UUID.class),
                                            "OUTSOURCE".equals(c.rate().unitKind())
                                                    ? "OUTSOURCE"
                                                    : c.rate().kind(),
                                            c.amount(),
                                            c.basis());
                                },
                                id)
                        : List.of();
        var accepted = "CLOSED".equals(r.status()) ? proof(id) : null;
        BigDecimal total =
                money && accepted != null
                        ? db.queryForObject(
                                """
            select (proof->>'actualCost')::numeric from maint.wo_execution
            where wo_id=? and id=? and action='complete'
            """,
                                BigDecimal.class,
                                id,
                                accepted.completion())
                        : null;
        if (total != null) {
            // 完工原件为核定总额，已列出的费率明细只计一次。差额保留原符号，不猜测物料分类。
            var difference =
                    total.subtract(
                            costs.stream()
                                    .map(Cost::amount)
                                    .reduce(BigDecimal.ZERO, BigDecimal::add));
            if (difference.signum() != 0)
                costs.add(new Cost(accepted.completion(), "完工核定差额", difference, "完工核定总额减已列费率明细"));
        }
        return db.query(
                        """
            select w.doc_no,p.project_id,p.subitem_id from maint.work_order w left join maint.project_order p on p.wo_id=w.id where w.id=?
            """,
                        (q, n) ->
                                new Work(
                                        id,
                                        q.getString(1),
                                        r.status(),
                                        r.device(),
                                        r.place(),
                                        q.getObject(2, UUID.class),
                                        q.getObject(3, UUID.class),
                                        r.version(),
                                        List.copyOf(costs),
                                        total != null,
                                        accepted != null),
                        id)
                .getFirst();
    }

    public Closed proof(UUID id) {
        return db
                .query(
                        """
            select w.equipment_id,p.project_id,p.subitem_id,c.id,a.acted_at,c.actor
            from maint.work_order w join maint.wo_action a on a.wo_id=w.id and a.version=w.version and a.action='accept'
            join maint.wo_acceptance_result b on b.wo_id=w.id and b.wo_version=a.version
            join maint.wo_execution c on c.id=b.completion_id and c.wo_id=w.id and c.action='complete' and c.proof is not null
            join maint.wo_execution x on x.id=b.execution_id and x.wo_id=w.id and x.action='accept' and x.proof is not null
            left join maint.project_order p on p.wo_id=w.id and p.subitem_id is not null
            where w.id=? and w.status='CLOSED' and a.to_state=w.status and c.actor=w.executor_id
            and x.completion_id=c.id and x.actor=a.actor for share of w
            """,
                        (q, n) ->
                                new Closed(
                                        id,
                                        q.getObject(1, UUID.class),
                                        q.getObject(2, UUID.class),
                                        q.getObject(3, UUID.class),
                                        q.getObject(4, UUID.class),
                                        q.getObject(5, OffsetDateTime.class),
                                        q.getObject(6, UUID.class)),
                        id)
                .stream()
                .findFirst()
                .orElse(null);
    }

    public boolean converted(UUID origin, int version, UUID project, UUID equipment) {
        return !db.queryForList(
                        """
            select w.id from maint.work_order w join maint.project_order p on p.wo_id=w.id
            join maint.wo_action a on a.wo_id=w.id and a.version=w.version
            where w.id=? and w.equipment_id=? and w.status='CONVERTED' and a.action='to-project'
              and a.to_state=w.status and w.version=?+1 and p.source_version=? and p.project_id=?
              and p.subitem_id is null for share of w
            """,
                        UUID.class,
                        origin,
                        equipment,
                        version,
                        version,
                        project)
                .isEmpty();
    }

    @org.springframework.beans.factory.annotation.Autowired private WorkQuality quality;

    public List<Control> controls(UUID order) {
        read(order);
        return quality.items(orders.load(order, false)).stream()
                .map(x -> new Control(x.id(), x.kind(), x.title(), x.result(), x.evidence()))
                .toList();
    }

    public void progress(
            UUID project,
            UUID item,
            int revision,
            UUID order,
            int version,
            LocalDate day,
            int percent) {
        access.requireWrite("PROJECT", project);
        var actor = orders.actor().userId();
        var locked = orders.load(order, true);
        var w = read(order);
        if (!rights.has(actor, "project:progress:report")
                || !project.equals(w.project())
                || !item.equals(w.item())
                || !"IN_PROGRESS".equals(locked.status())
                || locked.version() != version
                || percent < 0
                || percent >= COMPLETE_PERCENT) throw WorkOrderService.stale();
        db.update(
                """
            insert into maint.project_progress(wo_id,wo_version,project_id,subitem_id,version,created_at,created_by,day_reported,percent)
            values(?,?,?,?,?,?,?,?,?)
            """,
                order,
                version,
                project,
                item,
                revision,
                OffsetDateTime.now(clock),
                actor,
                day,
                percent);
    }

    public void bindSteps(
            UUID project,
            UUID item,
            UUID order,
            com.plant.eam.maint.api.MaintenanceOrderApi.Task task) {
        access.requireWrite("PROJECT", project);
        var actor = orders.actor().userId();
        var w = read(order);
        if (!rights.has(actor, "maint:wo:create")
                || !project.equals(w.project())
                || !item.equals(w.item())
                || !"DRAFT".equals(w.state())) throw WorkOrderService.stale();
        var original =
                new com.plant.eam.maint.api.MaintenanceOrderApi.Order(
                        item, actor, w.equipment(), "PROJECT", List.of(task), null, null, null);
        db.update(
                "insert into maint.wo_maintenance(wo_id,source_key,original,created_at,created_by) values(?,?,?::jsonb,?,?)",
                order,
                item,
                json.writeValueAsString(original),
                OffsetDateTime.now(clock),
                actor);
    }

    public UUID corrective(UUID project, UUID issue, UUID equipment, UUID location, String title) {
        access.requireWrite("PROJECT", project);
        var actor = orders.actor().userId();
        if (!rights.has(actor, "maint:wo:create") || !rights.has(actor, "maint:wo:view"))
            throw WorkOrderService.absent();
        var now = OffsetDateTime.now(clock);
        var match = locations.require(equipment, location, now);
        var row =
                orders.create(
                        new WorkOrderService.FaultReport(
                                equipment, location, match.installationId(), now, title),
                        "PROJECT",
                        "PROJECT",
                        null);
        db.update(
                "insert into maint.project_correction(wo_id,project_id,issue_id,created_at,created_by) values(?,?,?,?,?)",
                row.id(),
                project,
                issue,
                now,
                actor);
        return read(row.id()).id();
    }

    public boolean corrects(UUID project, UUID issue, UUID order) {
        access.requireRead("PROJECT", project);
        var original = read(order);
        return original.project() == null
                && Boolean.TRUE.equals(
                        db.queryForObject(
                                "select exists(select 1 from maint.project_correction where project_id=? and issue_id=? and wo_id=?)",
                                Boolean.class,
                                project,
                                issue,
                                original.id()));
    }
}

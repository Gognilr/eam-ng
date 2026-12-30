package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.PlanModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.app.PlanReferences.*;

import com.plant.eam.common.Ids;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.inspection.api.ExecutionModel.InspectionReading;
import com.plant.eam.inspection.api.RiskCheckPlanApi;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
@NoDataScope(reason = "排查调度按措施和计划精确绑定，原属地及新目标分别核权，读取逐项经过巡检记录入口")
class RiskCheckPlans implements RiskCheckPlanApi {
    private final JdbcTemplate db;
    private final InspectionAccess access;
    private final PlanStore plans;
    private final TaskStore tasks;
    private final TaskMaterial material;
    private final PlanReferences refs;
    private final InspectionGeneration generation;
    private final InspectionRecords records;
    private final Ids ids;

    RiskCheckPlans(
            JdbcTemplate db,
            InspectionAccess access,
            PlanStore plans,
            TaskStore tasks,
            TaskMaterial material,
            PlanReferences refs,
            InspectionGeneration generation,
            InspectionRecords records,
            Ids ids) {
        this.db = db;
        this.access = access;
        this.plans = plans;
        this.tasks = tasks;
        this.material = material;
        this.refs = refs;
        this.generation = generation;
        this.records = records;
        this.ids = ids;
    }

    public UUID upsertRiskCheckPlan(
            UUID measure, UUID prior, UUID equipment, UUID item, String content, PlanDefinition d) {
        var actor = access.require(EDIT);
        if (measure == null
                || equipment == null
                || item == null
                || content == null
                || content.isBlank()
                || !d.enabled()
                || d.targetKind() == PlanTarget.SWITCH) throw bad();
        plans.serializeChanges();
        var id = prior == null ? ids.newId() : prior;
        var now = access.now();
        var target = refs.capture(d);
        var old = prior == null ? null : plans.find(id, true);
        if (old != null) {
            access.checker.requireWrite(PLAN, id);
            if (!refs.visible(old.definition(), old.target())
                    || !d.ownerOrgId().equals(old.definition().ownerOrgId())
                    || !Objects.equals(d.unitId(), old.definition().unitId())
                    || db.queryForList(
                                    """
                    select id from inspection.plan where id=? and risk_measure_id=? and risk_check and not risk_paused
                    """,
                                    UUID.class,
                                    id,
                                    measure)
                            .isEmpty()) throw missing();
        }
        if (d.unitId() != null && old == null && plans.unitPaused(d.unitId())) throw changed();
        var plan =
                new PlanStore.Plan(
                        id,
                        old == null ? 0 : old.version() + 1,
                        d,
                        target,
                        old == null ? null : old.reason(),
                        old == null ? null : old.unitReason(),
                        null);
        var snapshot = material.freeze(plan, List.of());
        TaskMaterial.requireRisk(snapshot, equipment, item, content);
        var pending = old == null ? List.<TaskStore.Pending>of() : tasks.pending(id, now);
        plans.save(plan, actor.userId(), now);
        if (db.update(
                        """
            update inspection.plan set risk_check=true,risk_measure_id=?,risk_equipment=?,risk_item=?,risk_content=?
            where id=? and version=?
            """,
                        measure,
                        equipment,
                        item,
                        content,
                        id,
                        plan.version())
                != 1) throw changed();
        for (var p : pending) tasks.withdraw(id, p, actor.userId(), now, "REGENERATE");
        generation.issue(plan, now, pending, actor);
        access.record(
                "plan.risk",
                PLAN,
                id,
                actor,
                Map.of("measure", measure, "item", item, "version", plan.version()));
        access.guard(
                actor,
                EDIT,
                () -> {
                    if (!refs.visible(d, target)) throw missing();
                    access.checker.requireWrite(PLAN, id);
                });
        return id;
    }

    public void pauseRisk(boolean disabled, UUID operator) {
        plans.serializeChanges();
        var now = access.now();
        for (var id :
                db.queryForList(
                        """
            select id from inspection.plan where risk_check and risk_measure_id is not null and risk_paused<>?
            order by id for update
            """,
                        UUID.class,
                        disabled)) {
            db.update(
                    """
                update inspection.plan set risk_paused=?,updated_at=?,updated_by=?,version=version+1 where id=?
                """,
                    disabled,
                    now,
                    operator,
                    id);
            if (disabled) {
                for (var p : tasks.pending(id, now))
                    tasks.withdraw(id, p, operator, now, "RISK_PAUSED");
            } else generation.issue(plans.find(id, true), now, List.of(), null);
        }
    }

    public List<InspectionReading> records(UUID measure, UUID plan) {
        access.require(FieldAccess.RECORD);
        return db
                .queryForList(
                        """
            select r.id from inspection.task t join inspection.record r on r.task_id=t.id
              and r.equipment_id=t.risk_equipment and r.check_item_id=t.risk_item
            where t.plan_id=? and t.risk_check and t.risk_measure_id=? order by r.record_at desc,r.id
            """,
                        UUID.class,
                        plan,
                        measure)
                .stream()
                .map(records::reading)
                .toList();
    }
}

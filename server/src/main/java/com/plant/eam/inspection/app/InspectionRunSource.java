package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.PlanReferences.TASK;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.spi.RunEventSourceProvider;
import com.plant.eam.common.security.NoDataScope;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;

/** 56 的来源回问，仅本次真实交点事务中已经固化的明确启停才成立。 */
@Component
@NoDataScope(reason = "回查已核任务、原操作、确认实物、原人原机和事件，不提供任意任务读取")
class InspectionRunSource implements RunEventSourceProvider {
    private final JdbcTemplate db;
    private final ObjectProvider<FieldAccess> access;
    private final ObjectProvider<ExecutionStore> store;

    InspectionRunSource(
            JdbcTemplate db,
            ObjectProvider<FieldAccess> access,
            ObjectProvider<ExecutionStore> store) {
        this.db = db;
        this.access = access;
        this.store = store;
    }

    private record Confirmed(UUID op, UUID machine, UUID actor)
            implements TransactionSynchronization {}

    void confirm(RunEventCmd cmd, UUID actor) {
        TransactionSynchronizationManager.registerSynchronization(
                new Confirmed(cmd.sourceActionId(), cmd.equipmentId(), actor));
    }

    public RunEventSource source() {
        return RunEventSource.INSPECTION;
    }

    public boolean authorized(UUID actor, RunEventCmd cmd) {
        if (cmd == null
                || cmd.source() != source()
                || !TASK.equals(cmd.sourceDocType())
                || cmd.eventType() == null
                || cmd.occurredAt() == null
                || cmd.deviceTime() == null
                || !cmd.occurredAt().isEqual(cmd.deviceTime())
                || cmd.remark() != null
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.getSynchronizations()
                        .contains(new Confirmed(cmd.sourceActionId(), cmd.equipmentId(), actor)))
            return false;
        var user = access.getObject().identity(null);
        if (!user.userId().equals(actor)) return false;
        var task = store.getObject().load(cmd.sourceDocId(), false);
        access.getObject().require(task, user, false);
        return task.open()
                && db
                        .queryForList(
                                """
                select e.seq from inspection.execution e join inspection.submission_machine m on m.op_id=e.op_id
                where e.task_id=? and e.op_id=? and e.action='insp.record.submit' and not e.time_suspect
                and e.actor_id=? and e.person_id=? and e.device_id=? and e.device_time=?
                and m.equipment_id=? and m.equipment_version=? and m.run_event=?
                """,
                                Integer.class,
                                cmd.sourceDocId(),
                                cmd.sourceActionId(),
                                actor,
                                user.personId(),
                                user.deviceId(),
                                cmd.deviceTime(),
                                cmd.equipmentId(),
                                cmd.version(),
                                cmd.eventType().name())
                        .stream()
                        .anyMatch(
                                seq ->
                                        task.stop(seq).equipment().stream()
                                                .anyMatch(
                                                        m ->
                                                                m.machine()
                                                                        .equipmentId()
                                                                        .equals(
                                                                                cmd
                                                                                        .equipmentId())));
    }
}

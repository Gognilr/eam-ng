package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.PlanReferences.TASK;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.spi.RunEventSourceProvider;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;

@Component
class SwitchSource implements RunEventSourceProvider {
    private final ObjectProvider<FieldAccess> access;
    private final ObjectProvider<ExecutionStore> stores;

    SwitchSource(ObjectProvider<FieldAccess> access, ObjectProvider<ExecutionStore> stores) {
        this.access = access;
        this.stores = stores;
    }

    private record Ticket(UUID actor, RunEventCmd cmd) implements TransactionSynchronization {}

    void confirm(UUID actor, RunEventCmd cmd) {
        TransactionSynchronizationManager.registerSynchronization(new Ticket(actor, cmd));
    }

    public RunEventSource source() {
        return RunEventSource.SWITCH_TASK;
    }

    public boolean authorized(UUID actor, RunEventCmd cmd) {
        if (cmd == null
                || cmd.source() != source()
                || !TASK.equals(cmd.sourceDocType())
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.getSynchronizations()
                        .contains(new Ticket(actor, cmd))) return false;
        var store = stores.getObject();
        var field = access.getObject();
        var user = field.identity(null);
        var task = store.load(cmd.sourceDocId(), false, true);
        field.require(task, user, task.plan().nfcRequired());
        var point = task.points().get(1);
        store.requirePoint(task, 1, point == null ? null : point.id());
        boolean stop = cmd.eventType() == RunEventType.STOP;
        return actor.equals(user.userId())
                && (task.open() || task.status().startsWith("COMPLETED"))
                && !store.db
                        .queryForList(
                                """
                select id from inspection.switch_record where task_id=? and task_version=? and op_id=?
                and created_by=? and device_id=? and person_id=? and occurred_at=?
                and task_point_id is not distinct from cast(? as uuid)
                and (case when ? then outgoing else incoming end)=?
                and (case when ? then out_version else in_version end)=?
                """,
                                UUID.class,
                                task.id(),
                                task.open() ? task.version() : task.version() - 1,
                                cmd.sourceActionId(),
                                actor,
                                user.deviceId(),
                                user.personId(),
                                cmd.occurredAt(),
                                point == null ? null : point.id(),
                                stop,
                                cmd.equipmentId(),
                                stop,
                                cmd.version())
                        .isEmpty();
    }
}

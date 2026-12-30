package com.plant.eam.hazard.app;

import static com.plant.eam.hazard.app.HazardAccess.*;

import com.plant.eam.common.module.*;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.inspection.api.HazardOriginApi;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;

@Component
@NoDataScope(reason = "按本人有效核实规则、原件及终端范围下发，页末重取权限，撤回原号")
class HazardWindow implements SyncDatasetProvider {
    private final HazardAccess access;
    private final HazardOriginApi terminals;
    private final HazardService service;

    HazardWindow(HazardAccess access, HazardOriginApi terminals, HazardService service) {
        this.access = access;
        this.terminals = terminals;
        this.service = service;
    }

    public String moduleCode() {
        return "hazard";
    }

    public String datasetCode() {
        return "hazard.my-tasks";
    }

    public Page pullIncremental(SyncExecutionContext c, long cursor, long watermark, int limit) {
        throw bad();
    }

    private Map<UUID, Row> current(SyncExecutionContext context) {
        terminals.requireTerminal(context);
        var actor = access.actor(true);
        var rows = new TreeMap<UUID, Row>();
        if (!access.has(actor, VIEW)) return rows;
        var selected =
                access.db.queryForList(
                        """
                select id from hazard.hazard where (status='PENDING_VERIFY' and ?=any(verifier_ids))
                   or (status in ('PENDING_RECTIFY','RECTIFYING','PENDING_ACCEPT','PENDING_EVALUATION') and resp_person_id=?)
                   or status='PENDING_ACCEPT'
                order by id for share
                """,
                        UUID.class,
                        actor.userId(),
                        actor.personId());
        for (var id : selected) {
            if (!access.visible(actor, id)) continue;
            var task = service.get(actor, id);
            if (Collections.disjoint(
                    task.availableActions(),
                    List.of(
                            "verify",
                            "complete",
                            "accept",
                            "accept-fail",
                            "record-temp-measures",
                            "add-photos"))) continue;
            var seq =
                    access.db.queryForObject(
                            "select sync_seq from hazard.hazard where id=?", Long.class, id);
            rows.put(
                    id,
                    new Row(
                            id,
                            task.version(),
                            seq,
                            Map.of(
                                    "hazardId",
                                    id,
                                    "version",
                                    task.version(),
                                    "no",
                                    task.no(),
                                    "status",
                                    task.status(),
                                    "foundAt",
                                    task.foundAt())));
        }
        return rows;
    }

    public Page pullWindowed(SyncExecutionContext context, List<LocalVersion> held, int limit) {
        if (context == null
                || held == null
                || limit <= 0
                || !TransactionSynchronizationManager.isActualTransactionActive()) throw bad();
        var local = new TreeMap<UUID, Long>();
        for (var row : held) {
            if (row == null
                    || row.id() == null
                    || row.version() < 0
                    || local.putIfAbsent(row.id(), row.version()) != null) throw bad();
        }
        var desired = current(context);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly || !desired.equals(current(context))) throw changed();
                    }
                });
        var removed =
                local.keySet().stream()
                        .filter(k -> !desired.containsKey(k))
                        .limit((long) limit + 1)
                        .toList();
        if (removed.size() > limit)
            return new Page(List.of(), removed.subList(0, limit), null, true, true);
        var rows = new ArrayList<Row>();
        for (var row : desired.values()) {
            if (Objects.equals(row.version(), local.get(row.id()))) continue;
            if (rows.size() + removed.size() == limit)
                return new Page(rows, removed, null, true, true);
            rows.add(row);
        }
        return new Page(rows, removed, null, false, true);
    }
}

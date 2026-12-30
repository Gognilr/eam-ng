package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.app.InspectionDatasets.*;
import static com.plant.eam.inspection.app.PlanReferences.TASK;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.SyncDatasetProvider.Row;
import com.plant.eam.common.module.SyncExecutionContext;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.TerminalCapabilityApi;
import com.plant.eam.inspection.api.ExecutionModel.LastReading;
import com.plant.eam.inspection.api.InspectionModel.CheckItem;
import com.plant.eam.inspection.api.PlanModel.*;
import com.plant.eam.inspection.app.ExecutionStore.Task;
import com.plant.eam.inspection.domain.InspectionErrors;
import com.plant.eam.org.api.OrgQueryApi;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** P4 的一个 pull 事务内共用同一时点和授权原件，下一页重新取权。 */
@Component
@NoDataScope(reason = "候选限任务写范围、本班或本人在任岗位和交叠时间窗；逐项核验原件、现对象与本机，提交前再核")
class InspectionWindow {
    private final InspectionAccess access;
    private final FieldAccess field;
    private final ExecutionStore store;
    private final TaskMaterial material;
    private final InspectionSubmission submissions;
    private final ParamApi params;
    private final OrgQueryApi org;
    private final TerminalCapabilityApi terminal;
    private final AnomalyQueryService anomalies;
    private final FieldDesk desk;
    private final SwitchService switches;

    InspectionWindow(
            InspectionAccess access,
            FieldAccess field,
            ExecutionStore store,
            TaskMaterial material,
            InspectionSubmission submissions,
            ParamApi params,
            OrgQueryApi org,
            TerminalCapabilityApi terminal,
            AnomalyQueryService anomalies,
            FieldDesk desk,
            SwitchService switches) {
        this.desk = desk;
        this.switches = switches;
        this.access = access;
        this.field = field;
        this.store = store;
        this.material = material;
        this.submissions = submissions;
        this.params = params;
        this.org = org;
        this.terminal = terminal;
        this.anomalies = anomalies;
    }

    private int hours(String code) {
        int value = params.requiredInteger(code);
        if (value < 0) throw new IllegalStateException("巡检窗口小时数配置无效");
        return value;
    }

    private record Candidate(
            UUID id,
            long sequence,
            UUID plan,
            UUID owner,
            UUID unit,
            UUID team,
            UUID post,
            UUID postOrg,
            UUID target,
            String kind) {
        boolean matches(PlanDefinition d) {
            return owner.equals(d.ownerOrgId())
                    && Objects.equals(unit, d.unitId())
                    && Objects.equals(team, d.execOrgId())
                    && Objects.equals(post, d.execPostId())
                    && Objects.equals(postOrg, d.execPostOrgId())
                    && target.equals(d.targetId())
                    && kind.equals(d.targetKind().name());
        }
    }

    private List<Candidate> candidates(UserPrincipal user, OffsetDateTime now) {
        var scope = access.scope(TASK, true);
        var postsNow = org.currentPostIds(user.personId());
        var lower = now.minusHours(hours("inspection.pull-past-hours"));
        var upper = now.plusHours(hours("inspection.pull-future-hours"));
        return store.db.query(
                """
                select id,sync_seq,plan_id,owner_org_id,unit_id,exec_org_id,exec_post_id,exec_post_org_id,
                       coalesce(route_id,obj_group_id),target_kind
                from inspection.task where (not risk_check or risk_measure_id is not null) and target_kind in ('ROUTE','OBJ_GROUP')
                  and status<>'CANCELLED' and withdrawn_at is null and window_end>=? and window_start<=?
                  and (exec_org_id=? or exec_post_id=any(cast(? as uuid[])))
                  and (? or owner_org_id=any(cast(? as uuid[])))
                order by window_start,id for share
                """,
                (r, n) ->
                        new Candidate(
                                r.getObject(1, UUID.class),
                                r.getLong(2),
                                r.getObject(3, UUID.class),
                                r.getObject(4, UUID.class),
                                r.getObject(5, UUID.class),
                                r.getObject(6, UUID.class),
                                r.getObject(7, UUID.class),
                                r.getObject(8, UUID.class),
                                r.getObject(9, UUID.class),
                                r.getString(10)),
                lower,
                upper,
                user.orgUnitId(),
                postsNow.toArray(UUID[]::new),
                scope.allOrganizations(),
                PlanStore.organizations(scope));
    }

    private record Allowed(
            Candidate candidate,
            Task task,
            List<TaskEquipment> machines,
            List<String> actions,
            boolean materials) {}

    private record ReadingKey(TaskEquipment machine, List<CheckItem> items) {}

    private final class Pull implements TransactionSynchronization {
        final SyncExecutionContext context;
        final UserPrincipal actor;
        final OffsetDateTime now = access.now();
        final List<Allowed> allowed = new ArrayList<>();
        final InspectionSubmission.History history = new InspectionSubmission.History();
        final Map<TaskEquipment, TaskEquipment> refreshed = new HashMap<>();
        final Map<ReadingKey, List<LastReading>> values = new HashMap<>();
        final Map<Task, List<AnomalyQueryService.Open>> open = new LinkedHashMap<>();

        Pull(SyncExecutionContext context) {
            this.context = context;
            actor = field.verified(context);
            if (!access.permissions.has(actor.userId(), FieldAccess.EXECUTE)) return;
            var candidates = candidates(actor, now);
            if (!terminal.lockForPull()) throw denied();
            boolean nfc = !candidates.isEmpty() && terminal.lockNfc();
            int late = hours("inspection.late-submit-hours");
            for (var candidate : candidates) {
                if (!access.checker.canRead(TASK, candidate.id())) continue;
                var task = store.load(candidate.id(), false);
                if (!candidate.matches(task.plan()) || task.plan().nfcRequired() && !nfc) continue;
                try {
                    field.require(task, actor, false);
                    var machines = material.current(task, store, refreshed);
                    boolean materials = task.open() && !now.isAfter(task.end().plusHours(late));
                    allowed.add(
                            new Allowed(
                                    candidate,
                                    task,
                                    machines,
                                    InspectionExecution.taskActions(task, now, late),
                                    materials));
                } catch (BizException stale) {
                    // 已转移、失权、停用或换绑：仅撤下该原件。配置、身份或上游故障不能当空窗口。
                    if (!CommonErrors.NOT_FOUND.code().equals(stale.code())
                            && !CommonErrors.VERSION_CONFLICT.code().equals(stale.code())
                            && !InspectionErrors.TARGET.responseCode().equals(stale.code()))
                        throw stale;
                }
            }
        }

        private Map<String, Object> readings(Allowed entry) {
            var task = entry.task();
            var found = new LinkedHashMap<UUID, List<LastReading>>();
            for (var machine : entry.machines()) {
                var id = machine.machine().equipmentId();
                var key = new ReadingKey(machine, task.items(id));
                var prior =
                        values.computeIfAbsent(
                                key, k -> submissions.lastReadings(task, machine, now, history));
                if (!prior.isEmpty()) found.put(id, prior);
            }
            return found.isEmpty() ? null : InspectionPayload.readings(task, found);
        }

        private Map<UUID, Row> specialRows() {
            var result = new LinkedHashMap<UUID, Row>();
            if (!access.permissions.has(actor.userId(), FieldAccess.EXECUTE)) return result;
            for (var task : desk.desk(true).tasks()) {
                if (task.closed() || !actor.orgUnitId().equals(task.orgId())) continue;
                var seq =
                        store.db.queryForObject(
                                "select sync_seq from inspection.special_subtask where id=? for share",
                                Long.class,
                                task.id());
                var fields = new LinkedHashMap<String, Object>();
                fields.put("subtaskId", task.id());
                fields.put("version", task.version());
                fields.put("name", task.name());
                fields.put("dueAt", task.dueAt());
                fields.put("items", task.items());
                fields.put("completed", task.results().stream().map(r -> r.seq()).toList());
                result.put(task.id(), InspectionPayload.row(store.json, task.id(), seq, fields));
            }
            return result;
        }

        private Map<UUID, Row> switchRows() {
            var result = new LinkedHashMap<UUID, Row>();
            if (!access.permissions.has(actor.userId(), FieldAccess.EXECUTE)
                    || !access.permissions.has(actor.userId(), "asset:run-event:record")
                    || !access.permissions.has(actor.userId(), "asset:equipment:view"))
                return result;
            for (var row : switches.at(actor, now)) {
                var task = store.load(row.id(), false, true);
                store.db.query(
                        "select sync_seq,plan_id from inspection.task where id=?",
                        r -> {
                            var fields =
                                    InspectionPayload.summary(
                                            task,
                                            r.getObject(2, UUID.class),
                                            row.availableActions(),
                                            false);
                            result.put(
                                    row.id(),
                                    InspectionPayload.row(
                                            store.json, row.id(), r.getLong(1), fields));
                        },
                        row.id());
            }
            return result;
        }

        private Map<UUID, Row> specialSnapshot;
        private Map<UUID, Row> switchSnapshot;

        Map<UUID, Row> project(String code) {
            if (SPECIALS.equals(code)) return specialSnapshot = specialRows();
            var result = new LinkedHashMap<UUID, Row>();
            var marked = new HashSet<UUID>();
            if (TASKS.equals(code)) result.putAll(switchSnapshot = switchRows());
            for (var entry : allowed) {
                if (!entry.materials() && !TASKS.equals(code)) continue;
                var task = entry.task();
                var fields =
                        switch (code) {
                            case TASKS ->
                                    InspectionPayload.summary(
                                            task,
                                            entry.candidate().plan(),
                                            entry.actions(),
                                            entry.materials());
                            case InspectionDatasets.ROUTES ->
                                    InspectionPayload.route(task, actor, entry.actions());
                            case CHECKS -> InspectionPayload.checks(task, entry.machines());
                            case READINGS -> readings(entry);
                            case ANOMALIES -> {
                                var rows =
                                        open.computeIfAbsent(
                                                task, t -> anomalies.window(t, now, marked));
                                if (rows.isEmpty()) yield null;
                                var payload = InspectionPayload.base(task);
                                payload.put("anomalies", rows);
                                yield payload;
                            }
                            default -> throw bad();
                        };
                if (fields != null)
                    result.put(
                            task.id(),
                            InspectionPayload.row(
                                    store.json, task.id(), entry.candidate().sequence(), fields));
            }
            return result;
        }

        @Override
        public void beforeCommit(boolean readOnly) {
            if (readOnly || field.verified(context) != actor) throw denied();
            for (var entry : allowed)
                field.require(entry.task(), actor, entry.task().plan().nfcRequired());
            if (specialSnapshot != null && !specialSnapshot.equals(specialRows())) throw changed();
            if (switchSnapshot != null && !switchSnapshot.equals(switchRows())) throw changed();
            submissions.recheck(history);
            var marked = new HashSet<UUID>();
            open.forEach(
                    (task, rows) -> {
                        if (!rows.equals(anomalies.window(task, now, marked))) throw changed();
                    });
            if (access.actor() != actor) throw denied();
        }
    }

    Map<UUID, Row> rows(SyncExecutionContext context, String code) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) throw denied();
        for (var callback : TransactionSynchronizationManager.getSynchronizations()) {
            if (callback instanceof Pull pull) {
                if (!context.equals(pull.context) || access.actor() != pull.actor) throw denied();
                return pull.project(code);
            }
        }
        var pull = new Pull(context);
        TransactionSynchronizationManager.registerSynchronization(pull);
        return pull.project(code);
    }
}

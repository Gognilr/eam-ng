package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.AnomalyStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.inspection.api.AnomalyModel.UrgentReported;
import com.plant.eam.inspection.api.HazardOriginApi;
import com.plant.eam.inspection.domain.AnomalyRules;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@NoDataScope(reason = "异常原件按发现号、唯一分支和目标版本核对，紧急上报只在原上报事务内发出")
@Transactional(propagation = Propagation.MANDATORY)
class HazardOrigins implements HazardOriginApi {
    private final AnomalyStore store;
    private final AnomalyAccess access;
    private final InspectionAccess user;
    private final FieldAccess field;

    HazardOrigins(
            AnomalyStore store, AnomalyAccess access, InspectionAccess user, FieldAccess field) {
        this.store = store;
        this.access = access;
        this.user = user;
        this.field = field;
    }

    public void requireTerminal(com.plant.eam.common.module.SyncExecutionContext context) {
        field.verified(context);
    }

    @Transactional(readOnly = true)
    public boolean visible(UUID anomaly) {
        return user.permissions.has(user.actor().userId(), VIEW)
                && access.allowed(store.get(anomaly, false), false)
                && (user.permissions.has(user.actor().userId(), FieldAccess.RECORD)
                        || !Boolean.TRUE.equals(
                                store.db.queryForObject(
                                        """
                        select exists(select 1 from inspection.anomaly_branch b
                        join inspection.anomaly_occurrence o on o.id=b.occurrence_id and o.anomaly_id=b.anomaly_id
                        where b.anomaly_id=? and b.target_type='HAZARD' and o.record_id is not null)
                        """,
                                        Boolean.class,
                                        anomaly)));
    }

    private Origin source(State s, UUID occurrence, boolean urgent) {
        var proof =
                urgent
                        ? org
                                .springframework
                                .transaction
                                .support
                                .TransactionSynchronizationManager
                                .getSynchronizations()
                                .stream()
                                .filter(AnomalyIntake.UrgentSource.class::isInstance)
                                .map(AnomalyIntake.UrgentSource.class::cast)
                                .filter(
                                        t ->
                                                s.id().equals(t.key())
                                                        && occurrence.equals(t.occurrence())
                                                        && user.actor().userId().equals(t.actor()))
                                .findFirst()
                                .orElseThrow(InspectionAccess::missing)
                        : null;
        var b =
                store.branches(s.id()).stream()
                        .filter(
                                v ->
                                        v.active()
                                                && "HAZARD".equals(v.targetType())
                                                && v.occurrenceId().equals(occurrence))
                        .findFirst()
                        .orElseThrow(InspectionAccess::missing);
        return store
                .db
                .query(
                        """
                select person_id,description,phenomenon_code,photo_ids,found_at from inspection.anomaly_occurrence
                where id=? and anomaly_id=? and (not ? or source='URGENT_BUTTON')
                """,
                        (r, n) ->
                                new Origin(
                                        b.id(),
                                        s.id(),
                                        occurrence,
                                        s.target().equipment(),
                                        s.target().location(),
                                        s.target().owner(),
                                        id(r, "person_id"),
                                        r.getString(2),
                                        r.getString(3),
                                        proof == null ? null : proof.criticality(),
                                        photos(r, "photo_ids"),
                                        time(r, "found_at"),
                                        urgent),
                        occurrence,
                        s.id(),
                        urgent)
                .stream()
                .findFirst()
                .orElseThrow(InspectionAccess::missing);
    }

    public Origin urgent(UrgentReported event) {
        var s = store.get(event.anomalyId(), true);
        if (!s.dual()) throw missing();
        var source = source(s, event.occurrenceId(), true);
        if (!source.person().equals(user.require(REPORT).personId())
                || !source.person().equals(event.personId())
                || !source.photos().equals(event.photoIds())
                || !source.owner().equals(event.ownerOrgId())
                || !Objects.equals(source.equipment(), event.equipmentId())
                || !Objects.equals(source.location(), event.locationId())
                || !source.at().isEqual(event.foundAt())) throw missing();
        access.require(s, true);
        return source;
    }

    public Origin transfer(UUID anomaly, int version) {
        var p = user.require(HANDLE);
        user.require(VIEW);
        var s = store.get(anomaly, true);
        access.require(s, true);
        if (s.version() != version) throw changed();
        if (Boolean.TRUE.equals(
                store.db.queryForObject(
                        """
                select exists(select 1 from inspection.anomaly_occurrence
                where anomaly_id=? and id=? and record_id is not null)
                """,
                        Boolean.class,
                        anomaly,
                        s.occurrence()))) user.require(FieldAccess.RECORD);
        if (!"PENDING".equals(s.status())
                || s.dual()
                || s.requested()
                || store.branches(anomaly).stream()
                        .anyMatch(b -> b.active() && b.targetId() != null))
            throw AnomalyRules.stage();
        var now = user.now();
        store.retireUnsent(anomaly);
        store.request(
                anomaly,
                s.occurrence(),
                "HAZARD",
                "SOURCE",
                new AnomalyStore.Origin(
                        p.userId(), p.personId(), p.deviceId(), null, now, now, false));
        user.guard(p, HANDLE, () -> access.require(s, true));
        return source(s, s.occurrence(), false);
    }

    public void progress(
            UUID branch,
            UUID occurrence,
            UUID hazard,
            String no,
            int version,
            String status,
            OffsetDateTime at) {
        var keys =
                store.db.queryForList(
                        """
                select anomaly_id from inspection.anomaly_branch where id=? and occurrence_id=? and target_type='HAZARD'
                and active and (target_id is null or (target_id=? and target_no=?))
                """,
                        UUID.class,
                        branch,
                        occurrence,
                        hazard,
                        no);
        if (keys.size() != 1) return;
        var s = store.get(keys.getFirst(), true);
        if (!Set.of("PENDING", "HANDLING").contains(s.status())) return;
        int changedRows =
                store.db.update(
                        """
                update inspection.anomaly_branch set target_id=?,target_no=?,linked_at=coalesce(linked_at,?),
                    state_at=?,stage=?,hazard_version=? where id=? and occurrence_id=? and active
                    and ((target_id is null and ?=0) or (target_id=? and target_no=?))
                    and (hazard_version is null or hazard_version<?)
                """,
                        hazard,
                        no,
                        at,
                        at,
                        status,
                        version,
                        branch,
                        occurrence,
                        version,
                        hazard,
                        no,
                        version);
        if (changedRows == 0) return;
        var actor = version == 0 ? user.actor() : null;
        var response = AnomalyRules.response("HAZARD", status, s.dual());
        var next = response == null ? "HANDLING" : response;
        written(
                store.db.update(
                        """
                update inspection.anomaly set status=?,version=version+1,updated_at=?,updated_by=?,
                handling_mode=?,handling_doc_type=?,handling_doc_id=?,handling_doc_no=?,handled_by=coalesce(handled_by,?),handled_at=coalesce(handled_at,?),
                closed_at=? where id=? and version=?
                """,
                        next,
                        at,
                        actor == null ? null : actor.userId(),
                        s.dual() ? "DUAL" : "HAZARD",
                        s.dual() ? null : "HAZARD",
                        s.dual() ? null : hazard,
                        s.dual() ? null : no,
                        actor == null ? null : actor.personId(),
                        at,
                        "ELIMINATED".equals(next) ? at : null,
                        s.id(),
                        s.version()));
        store.history(
                s.id(),
                s.version() + 1,
                "STATE_HAZARD",
                s.status(),
                next,
                AnomalyStore.Origin.system(at, at),
                null,
                null,
                List.of(),
                occurrence);
        user.record(
                "anomaly.hazard",
                DOC,
                s.id(),
                actor,
                Map.of("branch", branch, "version", version, "state", status));
    }
}

package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.AnomalyStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.inspection.domain.AnomalyRules;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.*;
import com.plant.eam.maint.api.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

@Component
@NoDataScope(reason = "平台关联先核双端范围和处置权，回写只接受有效 SOURCE 对应的准确目标和时间，不能由调用方指定异常状态")
class AnomalyLifecycle implements DocSummaryProvider, DocLinkPermissionProvider {
    private final AnomalyStore store;
    private final ObjectProvider<WorkOrderApi> work;
    private final ObjectProvider<InspectionAccess> access;
    private final AnomalyAccess visibility;

    AnomalyLifecycle(
            AnomalyStore store,
            ObjectProvider<InspectionAccess> access,
            AnomalyAccess visibility,
            ObjectProvider<WorkOrderApi> work) {
        this.work = work;
        this.store = store;
        this.access = access;
        this.visibility = visibility;
    }

    public String docType() {
        return DOC;
    }

    public String permissionCode(DocRef source) {
        access.getObject().require(HANDLE);
        var s = store.get(source.docId(), false);
        visibility.require(s, true);
        if (!"PENDING".equals(s.status()) && !(s.dual() && "HANDLING".equals(s.status())))
            throw AnomalyRules.stage();
        return HANDLE;
    }

    public DocSummary summary(UUID id) {
        access.getObject().require(VIEW);
        var s = store.get(id, false);
        visibility.require(s, false);
        return new DocSummary(
                s.no(),
                Objects.toString(s.name(), "巡检异常"),
                s.status(),
                null,
                null,
                "/inspection/anomalies/" + id);
    }

    public ApprovalCard approvalCard(UUID id) {
        var doc = summary(id);
        return new ApprovalCard(List.of(new ApprovalField("异常单号", doc.docNo())), List.of());
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void linked(DocLinked e) {
        if (e.linkType() != LinkType.SOURCE
                || !DOC.equals(e.fromType())
                || !Set.of("WO", "HAZARD").contains(e.toType())) return;
        var s = store.get(e.fromId(), true);
        if (!s.no().equals(e.fromNo()) || e.toId() == null || e.toNo() == null || e.at() == null)
            throw missing();
        var branches = store.branches(s.id());
        for (var b : branches) {
            if (b.targetType().equals(e.toType()) && e.toId().equals(b.targetId())) return;
            if (b.linkedAt() != null && e.at().isBefore(b.linkedAt())) return;
            if (!b.active() && b.stateAt() != null && !e.at().isAfter(b.stateAt())) return;
        }
        if (!"PENDING".equals(s.status()) && !"HANDLING".equals(s.status())) return;
        if ("HANDLING".equals(s.status()) && !s.dual()) throw AnomalyRules.stage();
        var user = access.getObject().require(HANDLE);
        visibility.require(s, true);
        var now = access.getObject().now();
        var origin =
                new Origin(
                        user.userId(), user.personId(), user.deviceId(), null, e.at(), now, false);
        var branch =
                branches.stream()
                        .filter(b -> b.active() && b.targetType().equals(e.toType()))
                        .findFirst();
        if (branch.isPresent()
                && (branch.get().targetId() != null || e.at().isBefore(branch.get().requestedAt())))
            throw AnomalyRules.stage();
        if (branch.isEmpty()) {
            if (!"HAZARD".equals(e.toType()) || s.requested()) throw AnomalyRules.stage();
            store.retireUnsent(s.id());
            store.request(s.id(), s.occurrence(), "HAZARD", "SOURCE", origin);
        }
        if ("WO".equals(e.toType())) {
            var original =
                    work.getObject().visible(e.toId()).orElseThrow(InspectionAccess::missing);
            if (!original.docNo().equals(e.toNo())
                    || "DRAFT".equals(original.status())
                    || !e.toId()
                            .equals(
                                    store.db.queryForObject(
                                            "select pending_wo_id from inspection.anomaly_branch where id=?",
                                            UUID.class,
                                            branch.orElseThrow(InspectionAccess::missing).id())))
                throw missing();
        }
        // 只有已受理的正式工单才能建立 SOURCE。
        if (branch.isPresent() && "DRAFT".equals(branch.get().request()))
            throw AnomalyRules.stage();
        written(
                store.db.update(
                        """
                update inspection.anomaly_branch set target_id=?,target_no=?,linked_at=?,stage='LINKED'
                where anomaly_id=? and target_type=? and active and target_id is null
                """,
                        e.toId(),
                        e.toNo(),
                        e.at(),
                        s.id(),
                        e.toType()));
        written(
                store.db.update(
                        """
                update inspection.anomaly set status='HANDLING',version=version+1,updated_at=?,updated_by=?,
                    handling_mode=?,handling_doc_type=?,handling_doc_id=?,handling_doc_no=?,handled_by=?,handled_at=?
                where id=? and version=?
                """,
                        now,
                        user.userId(),
                        s.dual() ? "DUAL" : "WO".equals(e.toType()) ? "REPAIR" : "HAZARD",
                        s.dual() ? null : e.toType(),
                        s.dual() ? null : e.toId(),
                        s.dual() ? null : e.toNo(),
                        user.personId(),
                        now,
                        s.id(),
                        s.version()));
        store.history(
                s.id(),
                s.version() + 1,
                "LINK_" + e.toType(),
                s.status(),
                "HANDLING",
                origin,
                null,
                null,
                List.of(),
                s.occurrence());
        access.getObject()
                .record(
                        "anomaly.link",
                        DOC,
                        s.id(),
                        user,
                        Map.of("type", e.toType(), "version", s.version() + 1));
        access.getObject().guard(user, HANDLE, () -> visibility.require(s, true));
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void progress(WorkOrderProgress e) {
        if (e.at() == null || e.workOrderId() == null || !work.getObject().proven(e)) return;
        var s = store.get(e.anomalyId(), true);
        if (!e.equipmentId().equals(s.target().equipment())) return;
        var rows =
                store.db.query(
                        """
                select work_version from inspection.anomaly_branch
                where id=? and anomaly_id=? and target_type='WO' and active and target_id=?
                  and pending_wo_id=target_id and target_no=? for update
                """,
                        (r, n) -> r.getObject(1, Integer.class),
                        e.branchId(),
                        s.id(),
                        e.workOrderId(),
                        e.docNo());
        if (rows.size() != 1 || !AnomalyRules.newerWorkVersion(rows.getFirst(), e.version()))
            return;
        update("WO", e.workOrderId(), e.docNo(), e.status(), e.at(), e.equipmentId(), e.version());
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void closed(WorkOrderClosed event) {
        update("WO", event.workOrderId(), null, "CLOSED", event.closedAt(), event.equipmentId());
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void changed(DocStateChanged event) {
        if (Set.of("WO", "HAZARD").contains(event.docType()))
            update(
                    event.docType(),
                    event.docId(),
                    event.docNo(),
                    event.toState(),
                    event.at(),
                    null);
    }

    private void update(
            String type,
            UUID target,
            String number,
            String stage,
            OffsetDateTime at,
            UUID equipment) {
        update(type, target, number, stage, at, equipment, null);
    }

    private void update(
            String type,
            UUID target,
            String number,
            String stage,
            OffsetDateTime at,
            UUID equipment,
            Integer version) {
        if (at == null || target == null || stage == null) return;
        for (var key :
                store.db.queryForList(
                        """
                select anomaly_id from inspection.anomaly_branch where target_type=? and target_id=? and active
                    and hazard_version is null and (pending_wo_id is null) = ?
                order by anomaly_id
                """,
                        UUID.class,
                        type,
                        target,
                        version == null)) {
            var s = store.get(key, true);
            if (equipment != null && !equipment.equals(s.target().equipment())) continue;
            if (!"HANDLING".equals(s.status()) || !s.dual() && !target.equals(s.handling()))
                continue;
            var candidate =
                    store.branches(key).stream()
                            .filter(
                                    b ->
                                            b.active()
                                                    && b.targetType().equals(type)
                                                    && target.equals(b.targetId()))
                            .findFirst();
            if (candidate.isEmpty()) continue;
            var b = candidate.get();
            if (number != null && !number.equals(b.targetNo())
                    || version == null
                            && (at.isBefore(b.linkedAt())
                                    || b.stateAt() != null && !at.isAfter(b.stateAt()))
                    || AnomalyRules.response(type, b.stage(), false) != null) continue;
            var response = AnomalyRules.response(type, stage, s.dual());
            String next = response == null ? s.status() : response;
            boolean returned = "PENDING".equals(next);
            var now = access.getObject().now();
            written(
                    store.db.update(
                            """
                    update inspection.anomaly_branch set stage=?,state_at=?,active=?,work_version=? where id=? and active
                    """,
                            stage,
                            at,
                            !returned,
                            version,
                            b.id()));
            written(
                    store.db.update(
                            """
                    update inspection.anomaly set status=?,version=version+1,updated_at=?,updated_by=null,
                        handling_doc_type=case when ? then null else handling_doc_type end,
                        handling_doc_id=case when ? then null else handling_doc_id end,
                        handling_doc_no=case when ? then null else handling_doc_no end,closed_at=?
                    where id=? and version=?
                    """,
                            next,
                            now,
                            returned,
                            returned,
                            returned,
                            "ELIMINATED".equals(next) ? at : null,
                            key,
                            s.version()));
            store.history(
                    key,
                    s.version() + 1,
                    "STATE_" + type,
                    s.status(),
                    next,
                    Origin.system(at, now),
                    null,
                    null,
                    List.of(),
                    s.occurrence());
            access.getObject()
                    .record(
                            "anomaly.link-state",
                            DOC,
                            key,
                            null,
                            Map.of("version", s.version() + 1, "type", type, "to", next));
        }
    }
}

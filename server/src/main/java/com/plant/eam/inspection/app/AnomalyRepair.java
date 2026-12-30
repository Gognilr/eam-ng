package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.AnomalyModel.*;
import static com.plant.eam.inspection.app.AnomalyStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.file.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.maint.api.WorkOrderApi;
import com.plant.eam.maint.api.WorkOrderApi.*;
import com.plant.eam.maint.spi.RepairSource;
import com.plant.eam.notify.api.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.*;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.*;

@Component
@NoDataScope(reason = "自动草稿仅接本次受理事务。确认及重提同时核原发现、任务、附件、异常办理权及工单权限")
class AnomalyRepair implements RepairSource {
    private final AnomalyStore store;
    private final InspectionAccess access;
    private final AnomalyAccess visibility;
    private final ObjectProvider<WorkOrderApi> orders;
    private final ObjectProvider<DocLinkApi> links;
    private final ObjectProvider<FileApi> files;
    private final NotifyApi notify;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate next;
    private final FieldAccess field;

    AnomalyRepair(
            AnomalyStore store,
            InspectionAccess access,
            AnomalyAccess visibility,
            ObjectProvider<WorkOrderApi> orders,
            ObjectProvider<DocLinkApi> links,
            ObjectProvider<FileApi> files,
            NotifyApi notify,
            ApplicationEventPublisher events,
            PlatformTransactionManager manager,
            FieldAccess field) {
        this.store = store;
        this.access = access;
        this.visibility = visibility;
        this.orders = orders;
        this.links = links;
        this.files = files;
        this.notify = notify;
        this.events = events;
        this.field = field;
        next = new TransactionTemplate(manager);
        next.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private record Intake(Request key, UUID actor) implements TransactionSynchronization {}

    private record Urgent(Request key, UUID actor) {}

    private AnomalyBranch branch(UUID id) {
        return store.branches(id).stream()
                .filter(b -> b.active() && "WO".equals(b.targetType()))
                .findFirst()
                .orElseThrow(InspectionAccess::missing);
    }

    private UUID pending(UUID branch) {
        return store.db.queryForObject(
                "select pending_wo_id from inspection.anomaly_branch where id=?",
                UUID.class,
                branch);
    }

    // 此时报警原件已保存，草稿不赋予提交、查阅原件或代办权。
    void stage(UUID id) {
        var b = branch(id);
        if (b.targetId() != null || pending(b.id()) != null) return;
        var s = store.get(id, true);
        var request = new Request(id, b.id(), b.occurrenceId());
        var actor = access.actor().userId();
        TransactionSynchronizationManager.registerSynchronization(new Intake(request, actor));
        var draft = orders.getObject().createDraftFromSource(request);
        int changed =
                store.db.update(
                        """
                update inspection.anomaly_branch set draft_id=?,stage='SOURCE_DRAFT'
                where id=? and draft_id is null and active and target_id is null
                """,
                        draft,
                        b.id());
        if (changed == 1) {
            access.record("anomaly.repair-draft", DOC, id, access.actor(), Map.of("draft", draft));
            notify.publishEvent(
                    new NotifyEventCommand(
                            draft,
                            "inspection.anomaly.repair-draft",
                            Map.of("ownerOrgId", s.target().owner(), "level", s.level().name()),
                            DOC,
                            id));
        }
        if ("EMERGENCY".equals(b.request()) && s.target().equipment() != null)
            events.publishEvent(new Urgent(request, actor));
    }

    // 独立提交，抢修资料、规则或本人权限不足时不丢弃原始紧急上报。
    @TransactionalEventListener
    public void urgent(Urgent event) {
        try {
            next.executeWithoutResult(
                    tx -> {
                        if (!event.actor().equals(access.actor().userId())) throw denied();
                        orders.getObject().createAndSubmit(event.key());
                    });
        } catch (BizException blocked) {
            // 原来源草稿仍可由获权设备员在原处核对办理。
        }
    }

    public boolean visible(UUID id) {
        var u = access.actor();
        return access.permissions.has(u.userId(), VIEW)
                && access.checker.canRead(DOC, id)
                && visibility.allowed(store.get(id, false), false);
    }

    boolean allowed(State s) {
        var actor = access.actor();
        return s.target().equipment() != null
                && s.target().location() != null
                && List.of(
                                HANDLE,
                                VIEW,
                                "asset:equipment:view",
                                "asset:location:view",
                                "maint:wo:view",
                                "maint:wo:create")
                        .stream()
                        .allMatch(p -> access.permissions.has(actor.userId(), p))
                && visibility.allowed(s, true)
                && access.scope("WO", true).includesDocument(null, s.target().scope(), true);
    }

    boolean offer(State s) {
        if (!"PENDING".equals(s.status()) && !(s.dual() && "HANDLING".equals(s.status()))
                || !allowed(s)) return false;
        if (s.dual()
                && store.branches(s.id()).stream()
                        .noneMatch(
                                b ->
                                        b.active()
                                                && "WO".equals(b.targetType())
                                                && "EMERGENCY".equals(b.request())
                                                && b.targetId() == null
                                                && pending(b.id()) == null)) return false;
        if (!access.permissions.has(access.actor().userId(), FieldAccess.RECORD)
                && Boolean.TRUE.equals(
                        store.db.queryForObject(
                                """
                        select exists(select 1 from inspection.anomaly_occurrence
                            where anomaly_id=? and id=? and record_id is not null)
                        """,
                                Boolean.class,
                                s.id(),
                                s.occurrence()))) return false;
        return !Boolean.TRUE.equals(
                store.db.queryForObject(
                        """
                select exists(select 1 from inspection.anomaly_branch where anomaly_id=?
                    and target_type='WO' and active and (target_id is not null or pending_wo_id is not null))
                """,
                        Boolean.class,
                        s.id()));
    }

    void confirm(UUID id) {
        var b = branch(id);
        orders.getObject().createAndSubmit(new Request(id, b.id(), b.occurrenceId()));
    }

    private void authorize(State s) {
        var user = access.require(HANDLE);
        if (!allowed(s)) throw missing();
        if (user.deviceId() != null && field.verified(null) != user) throw denied();
        visibility.require(s, true);
        access.guard(
                user,
                HANDLE,
                () -> {
                    if (!allowed(s) || user.deviceId() != null && field.verified(null) != user)
                        throw denied();
                    visibility.require(s, true);
                });
    }

    public Source resolve(Request key, boolean confirm) {
        var s = store.get(key.anomalyId(), true);
        var b = branch(s.id());
        if (!b.id().equals(key.branchId()) || !b.occurrenceId().equals(key.occurrenceId()))
            throw changed();
        var auto =
                !confirm
                        && TransactionSynchronizationManager.getSynchronizations()
                                .contains(new Intake(key, access.actor().userId()));
        if (!auto) {
            authorize(s);
            if ("DRAFT".equals(b.request()) || !Set.of("PENDING", "HANDLING").contains(s.status()))
                throw changed();
        }
        var t = s.target();
        return store
                .db
                .query(
                        """
                select * from inspection.anomaly_occurrence where anomaly_id=? and id=?
                """,
                        (r, n) -> {
                            var record = id(r, "record_id");
                            var task = id(r, "task_id");
                            var images = photos(r, "photo_ids");
                            var p =
                                    store.json.readValue(
                                            r.getString("policy"), AnomalyPolicy.class);
                            if (!auto) {
                                if (r.getBoolean("time_suspect")
                                        || p.requirePhoto() && images.isEmpty()) throw bad();
                                if (record != null) {
                                    access.require(FieldAccess.RECORD);
                                    if (task == null
                                            || store.db
                                                            .queryForList(
                                                                    """
                            select k.id from inspection.record_key k join inspection.record r
                              on r.id=k.id and r.record_at=k.record_at and r.task_id=k.task_id
                            where k.id=? and k.task_id=? and k.equipment_id=? and r.op_id=?
                              and r.person_id=? and r.record_at=? and k.check_item_id=?
                              and k.point_code is not distinct from cast(? as varchar)
                              and r.equipment_id=k.equipment_id and r.check_item_id=k.check_item_id
                              and r.point_code is not distinct from k.point_code and r.owner_org_id=?
                              and r.unit_id is not distinct from cast(? as uuid) and not r.time_suspect
                              and r.photo_ids=cast(? as uuid[])
                            """,
                                                                    UUID.class,
                                                                    record,
                                                                    task,
                                                                    t.equipment(),
                                                                    id(r, "op_id"),
                                                                    id(r, "person_id"),
                                                                    time(r, "found_at"),
                                                                    s.item(),
                                                                    s.point(),
                                                                    t.owner(),
                                                                    t.unit(),
                                                                    images.toArray(UUID[]::new))
                                                            .size()
                                                    != 1) throw missing();
                                }
                                if (!images.isEmpty()) {
                                    var refs =
                                            files.getObject()
                                                    .forDocument(
                                                            record == null ? DOC : "INSP_EXECUTION",
                                                            record == null
                                                                    ? s.id()
                                                                    : id(r, "op_id"));
                                    if (!refs.stream()
                                            .filter(
                                                    f ->
                                                            "PHOTO".equals(f.category())
                                                                    && f.mimeType() != null
                                                                    && f.mimeType()
                                                                            .startsWith("image/"))
                                            .map(FileInfo::id)
                                            .toList()
                                            .containsAll(images)) throw missing();
                                }
                            }
                            return new Source(
                                    key,
                                    t.equipment(),
                                    t.location(),
                                    t.owner(),
                                    t.unit(),
                                    t.specialty(),
                                    t.domain(),
                                    id(r, "person_id"),
                                    time(r, "found_at"),
                                    time(r, "received_at"),
                                    r.getString("phenomenon_code"),
                                    r.getString("description"),
                                    r.getString("value"),
                                    r.getString("unit_code"),
                                    record,
                                    task,
                                    images,
                                    p.versionId(),
                                    p.defaultPriority(),
                                    "EMERGENCY".equals(b.request()));
                        },
                        s.id(),
                        key.occurrenceId())
                .stream()
                .findFirst()
                .orElseThrow(InspectionAccess::missing);
    }

    public void prepared(Request key, UUID draft, UUID wo) {
        written(
                store.db.update(
                        """
                update inspection.anomaly_branch set draft_id=?,pending_wo_id=?,stage='WO_DRAFT'
                where id=? and anomaly_id=? and occurrence_id=? and active and target_id is null
                  and pending_wo_id is null and (draft_id is null or draft_id=?)
                """,
                        draft,
                        wo,
                        key.branchId(),
                        key.anomalyId(),
                        key.occurrenceId(),
                        draft));
    }

    public void requireCurrent(Source source, UUID wo) {
        var fresh = resolve(source.request(), true);
        if (!fresh.equals(source) || !wo.equals(pending(source.request().branchId())))
            throw changed();
    }

    public void submitted(Source source, Result wo) {
        var s = store.get(source.request().anomalyId(), true);
        var b = branch(s.id());
        if (!wo.id().equals(pending(b.id())) || !b.id().equals(source.request().branchId()))
            throw changed();
        if (wo.id().equals(b.targetId())) return;
        links.getObject()
                .link(
                        new DocRef(DOC, s.id(), s.no()),
                        new DocRef("WO", wo.id(), wo.docNo()),
                        LinkType.SOURCE);
        if (!wo.id().equals(branch(s.id()).targetId())) throw changed();
    }

    Optional<AnomalyBranch> project(AnomalyBranch b) {
        if (!"WO".equals(b.targetType())) return Optional.of(b);
        var wo = b.targetId() == null ? pending(b.id()) : b.targetId();
        if (wo == null) return Optional.of(b);
        return orders.getObject()
                .visible(wo)
                .map(
                        w ->
                                new AnomalyBranch(
                                        b.id(),
                                        b.occurrenceId(),
                                        b.targetType(),
                                        b.request(),
                                        b.linkedAt() == null ? "WO_DRAFT" : w.status(),
                                        b.requestedAt(),
                                        wo,
                                        w.docNo(),
                                        b.linkedAt(),
                                        b.stateAt(),
                                        b.active()));
    }
}

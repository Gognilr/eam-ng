package com.plant.eam.project.app;

import static com.plant.eam.project.app.ProjectStore.*;
import static com.plant.eam.project.domain.ProjectRules.*;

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
import com.plant.eam.lifecycle.spi.ProjectTransfer.*;
import com.plant.eam.maint.api.ProjectExecutionApi;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.*;
import com.plant.eam.project.api.*;
import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProjectSources implements ProjectTransfer {
    private static final int TITLE_LENGTH = 180;
    private static final int ITEM_TITLE_LENGTH = 500;
    private static final int NANOS_PER_MICROSECOND = 1000;

    private final ProjectStore s;
    private final ProjectTypes types;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final AssetReferenceLockApi assets;
    private final DataScopeChecker scope;
    private final NumberingApi numbers;
    private final Ids ids;
    private final UserQueryApi users;
    private final BacklogApi backlog;
    private final ProjectBacklogApi pending;
    private final ObjectProvider<Sender> senders;
    private final ObjectProvider<DocLinkApi> links;
    private final ProjectExecutionApi work;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final ObjectProvider<com.plant.eam.project.spi.HandoverProof> handovers;

    public ProjectSources(
            ProjectStore s,
            ProjectTypes types,
            JdbcTemplate db,
            ObjectMapper json,
            AssetReferenceLockApi assets,
            DataScopeChecker scope,
            NumberingApi numbers,
            Ids ids,
            UserQueryApi users,
            BacklogApi backlog,
            ProjectBacklogApi pending,
            ObjectProvider<Sender> senders,
            ObjectProvider<DocLinkApi> links,
            ProjectExecutionApi work,
            org.springframework.context.ApplicationEventPublisher events,
            ObjectProvider<com.plant.eam.project.spi.HandoverProof> handovers) {
        this.s = s;
        this.types = types;
        this.db = db;
        this.json = json;
        this.assets = assets;
        this.scope = scope;
        this.numbers = numbers;
        this.ids = ids;
        this.users = users;
        this.backlog = backlog;
        this.pending = pending;
        this.senders = senders;
        this.links = links;
        this.work = work;
        this.events = events;
        this.handovers = handovers;
    }

    private void identity(ProjectFile f, UUID equipment, UUID location) {
        check(equipment != null || location != null);
        f.equipment = equipment;
        if (equipment != null) {
            scope.requireWrite("EQUIPMENT", equipment);
            var e = assets.lockEquipment(equipment);
            expect(location == null || location.equals(e.locationId()));
            location = e.locationId();
            f.owner = e.ownerOrgId();
            f.specialty = e.specialtyCode();
            f.domain = e.domainCode();
        }
        f.location = location;
        if (location != null) {
            scope.requireRead("ASSET_LOCATION", location);
            var l = assets.lockLocation(location);
            if (equipment == null) {
                scope.requireWrite("ASSET_LOCATION", location);
                f.owner = l.effectiveOwnerOrgId();
            } else expect(f.owner.equals(l.effectiveOwnerOrgId()));
        }
        expect(f.owner != null);
    }

    void define(ProjectFile f, Application a) {
        check(
                a != null
                        && Objects.equals(f.equipment, a.equipment())
                        && Objects.equals(f.location, a.location())
                        && f.type.equals(a.type()));
        check(
                text(a.title()).length() <= TITLE_LENGTH
                        && a.estimate() != null
                        && a.estimate().signum() >= 0
                        && a.start() != null
                        && a.end() != null
                        && !a.end().isBefore(a.start()));
        check(a.manager() != null && users.user(a.manager()).filter(UserRef::active).isPresent());
        f.title = text(a.title());
        f.necessity = text(a.necessity());
        f.estimate = a.estimate();
        f.manager = a.manager();
        f.start = a.start();
        f.end = a.end();
        f.extra = a.extra() == null ? Map.of() : Map.copyOf(a.extra());
        check(f.settings.fields().containsAll(f.extra.keySet()));
    }

    private ProjectFile base(String type, UUID equipment, UUID location) {
        var actor = s.require("project:apply");
        s.require("project:view");
        check(actor.deviceId() == null);
        var f = new ProjectFile();
        f.id = ids.newId();
        f.type = text(type);
        f.status = "APPLY";
        f.applicant = actor.id();
        f.settings = types.requireType(type);
        f.number = numbers.next(f.settings.numbering(), Map.of("project.type", type));
        identity(f, equipment, location);
        return f;
    }

    public UUID create(UUID op, Application a) {
        var actor = s.require("project:apply");
        var prior = s.replay(op, null, "create", a);
        if (prior != null) return prior;
        var original = a;
        var f = base(a.type(), a.equipment(), a.location());
        if (a.location() == null && f.equipment != null)
            a =
                    new Application(
                            a.equipment(),
                            f.location,
                            a.type(),
                            a.title(),
                            a.necessity(),
                            a.manager(),
                            a.estimate(),
                            a.start(),
                            a.end(),
                            a.extra(),
                            a.backlog(),
                            a.backlogVersion());
        define(f, a);
        if (a.backlog() != null) {
            check(!f.settings.turnaround());
            check(a.backlogVersion() != null);
            var b = pending.pending(a.backlog(), a.backlogVersion());
            expect(bound(f.equipment, b.equipment(), b.version(), a.backlogVersion()));
            f.sourceType = "PM_BACKLOG";
            f.sourceId = b.id();
            f.sourceVersion = b.version();
            f.items.add(
                    new Subitem(
                            ids.newId(),
                            b.title(),
                            f.equipment,
                            f.location,
                            b.id(),
                            b.version(),
                            null,
                            0,
                            null,
                            null));
        }
        s.save(f, "create", op, original, actor);
        if (f.sourceId != null) {
            add(f, f.items.getFirst(), actor.id());
            backlog.markPlanned(List.of(f.sourceId), f.id);
        }
        return f.id;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID receive(String type, UUID source, int version) {
        var actor = s.require("project:apply");
        check(Set.of("HAZARD", "WO").contains(type));
        scope.requireWrite(type, source);
        Source r =
                senders.stream()
                        .filter(a -> a.sourceType().equals(type))
                        .findFirst()
                        .orElseThrow(ProjectStore::hidden)
                        .original(source, version);
        expect(type.equals(r.type()) && bound(r.id(), source, r.version(), version));
        var f = base(type.equals("WO") ? "REPAIR" : "SAFETY", r.equipment(), r.location());
        f.sourceType = type;
        f.sourceId = source;
        f.sourceVersion = version;
        f.necessity = text(r.content());
        f.title = f.necessity.substring(0, Math.min(160, f.necessity.length()));
        f.estimate = r.estimate();
        var item =
                new Subitem(
                        ids.newId(),
                        f.title,
                        f.equipment,
                        f.location,
                        null,
                        null,
                        null,
                        0,
                        null,
                        null);
        f.items.add(item);
        s.save(f, "receive", ids.newId(), r, actor);
        add(f, item, actor.id());
        if ("WO".equals(type))
            links.getObject()
                    .link(
                            new DocRef("PROJECT", f.id, null),
                            new DocRef(type, source, null),
                            LinkType.SOURCE);
        return f.id;
    }

    void add(ProjectFile f, Subitem item, UUID actor) {
        db.update(
                "insert into project.assignment(project_id,equipment_id,subitem_id,backlog_id,created_by,created_at) values(?,?,?,?,?,?)",
                f.id,
                item.equipment(),
                item.id(),
                item.backlog(),
                actor,
                s.now());
    }

    void item(ProjectFile f, ProjectCommand c) {
        var actor = s.require("project:manage");
        var e = assets.lockEquipment(c.equipment());
        scope.requireWrite("EQUIPMENT", e.id());
        expect(
                e.ownerOrgId().equals(f.owner)
                        && e.locationId() != null
                        && (f.specialty == null || f.specialty.equals(e.specialtyCode()))
                        && (f.domain == null || f.domain.equals(e.domainCode())));
        scope.requireRead("ASSET_LOCATION", e.locationId());
        String title;
        if (c.backlog() != null) {
            check(c.sourceVersion() != null);
            var b = pending.pending(c.backlog(), c.sourceVersion());
            expect(e.id().equals(b.equipment()));
            title = b.title();
            backlog.markPlanned(List.of(b.id()), f.id);
        } else title = text(c.note());
        var row =
                new Subitem(
                        ids.newId(),
                        title,
                        e.id(),
                        e.locationId(),
                        c.backlog(),
                        c.sourceVersion(),
                        null,
                        0,
                        null,
                        null);
        add(f, row, actor.id());
        f.items.add(row);
    }

    static Subitem find(ProjectFile f, UUID id) {
        return f.items.stream()
                .filter(x -> x.id().equals(id))
                .findFirst()
                .orElseThrow(ProjectStore::hidden);
    }

    void order(ProjectFile f, UUID item) {
        var row = find(f, item);
        expect(
                row.order() == null
                        && row.location() != null
                        && row.title().length() <= ITEM_TITLE_LENGTH);
        UUID workId = work.create(f.id, row.id(), row.equipment(), row.location(), row.title());
        expect(
                workId != null
                        && db.update(
                                        "update project.assignment set order_id=? where project_id=? and subitem_id=? and order_id is null",
                                        workId,
                                        f.id,
                                        item)
                                == 1);
        f.items.set(
                f.items.indexOf(row),
                new Subitem(
                        row.id(),
                        row.title(),
                        row.equipment(),
                        row.location(),
                        row.backlog(),
                        row.backlogVersion(),
                        workId,
                        0,
                        null,
                        null));
    }

    @org.springframework.context.event.EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void closed(com.plant.eam.maint.api.WorkOrderClosed e) {
        var proof = work.proof(e.workOrderId());
        if (proof == null || proof.project() == null) return;
        expect(
                e.equipmentId().equals(proof.equipment())
                                && proof.at()
                                        .toInstant()
                                        .equals(
                                                e.closedAt()
                                                        .toInstant()
                                                        .truncatedTo(
                                                                java.time.temporal.ChronoUnit
                                                                        .MICROS))
                        || e.equipmentId().equals(proof.equipment())
                                && Math.abs(Duration.between(proof.at(), e.closedAt()).toNanos())
                                        < NANOS_PER_MICROSECOND);
        var f = s.raw(proof.project(), true);
        var x = find(f, proof.item());
        expect(proof.order().equals(x.order()) && proof.equipment().equals(x.equipment()));
        if (x.completion() != null) {
            expect(x.completion().equals(proof.completion()));
            return;
        }
        expect(
                db.update(
                                "update project.assignment set completion_id=?,completed_at=? where project_id=? and subitem_id=? and order_id=? and equipment_id=? and completion_id is null",
                                proof.completion(),
                                proof.at(),
                                f.id,
                                x.id(),
                                x.order(),
                                x.equipment())
                        == 1);
        var updated =
                new Subitem(
                        x.id(),
                        x.title(),
                        x.equipment(),
                        x.location(),
                        x.backlog(),
                        x.backlogVersion(),
                        x.order(),
                        100,
                        proof.completion(),
                        proof.at());
        f.items.set(f.items.indexOf(x), updated);
        s.save(f, "work-closed", ids.newId(), proof, null);
        returnResult(f, updated);
    }

    boolean returnResult(ProjectFile f, Subitem x) {
        if (x.completion() == null
                || Set.of("CANCELLED", "SUSPENDED", "REJECTED").contains(f.status)) return false;
        var direct = x.equals(f.items.getFirst()) && f.sourceId != null;
        if (x.backlog() == null && !direct) return false;
        if (needsHandover(f)
                && !handovers.stream()
                        .anyMatch(h -> h.verified(f.id, x.id(), x.order(), x.completion())))
            return false;
        var event =
                new Fulfilled(
                        f.id,
                        x.id(),
                        x.order(),
                        x.completion(),
                        x.completedAt(),
                        x.backlog() != null ? "PM_BACKLOG" : f.sourceType,
                        x.backlog() != null ? x.backlog() : f.sourceId,
                        x.backlog() != null ? x.backlogVersion() : f.sourceVersion,
                        x.equipment());
        var fresh =
                db.update(
                        """
            insert into project.delivery(project_id,subitem_id,order_id,completion_id,completed_at,
                source_type,source_id,source_version,created_at) values(?,?,?,?,?,?,?,?,?)
                on conflict(project_id,subitem_id) do nothing
            """,
                        f.id,
                        x.id(),
                        x.order(),
                        x.completion(),
                        x.completedAt(),
                        event.type(),
                        event.source(),
                        event.sourceVersion(),
                        s.now());
        expect(proven(event));
        if (fresh == 1) events.publishEvent(event);
        if (x.backlog() != null) expect(pending.completed(x.backlog(), f.id, x.order()));
        return true;
    }

    private boolean needsHandover(ProjectFile f) {
        return f.settings.needsPssr() || f.settings.turnaround() || "RENEWAL".equals(f.type);
    }

    public boolean proven(Fulfilled e) {
        var f = s.raw(e.project(), true);
        var x = find(f, e.item());
        if (db.queryForList(
                        """
            select id from project.delivery where project_id=? and subitem_id=? and order_id=? and completion_id=?
                and completed_at=? and source_type=? and source_id=? and source_version=?
            """,
                        UUID.class,
                        e.project(),
                        e.item(),
                        e.order(),
                        e.completion(),
                        e.at(),
                        e.type(),
                        e.source(),
                        e.sourceVersion())
                .isEmpty()) return false;
        if ("WO".equals(e.type())
                && !work.converted(e.source(), e.sourceVersion(), e.project(), e.equipment()))
            return false;
        var original = work.proof(e.order());
        if (original == null
                || !f.id.equals(original.project())
                || !x.id().equals(original.item())
                || !e.order().equals(x.order())
                || !e.equipment().equals(x.equipment())
                || !e.equipment().equals(original.equipment())
                || !e.at().isEqual(original.at())
                || !e.completion().equals(original.completion())
                || !e.completion().equals(x.completion())
                || Set.of("CANCELLED", "SUSPENDED", "REJECTED").contains(f.status)) return false;
        if (needsHandover(f)
                && handovers.stream()
                        .noneMatch(h -> h.verified(f.id, x.id(), x.order(), x.completion())))
            return false;
        return x.backlog() != null
                ? "PM_BACKLOG".equals(e.type())
                        && bound(x.backlog(), e.source(), x.backlogVersion(), e.sourceVersion())
                : x.equals(f.items.getFirst())
                        && e.type().equals(f.sourceType)
                        && f.sourceVersion != null
                        && bound(f.sourceId, e.source(), f.sourceVersion, e.sourceVersion());
    }
}

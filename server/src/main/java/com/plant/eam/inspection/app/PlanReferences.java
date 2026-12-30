package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.api.PlanModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.domain.CheckRules.invalid;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.org.api.*;
import java.util.*;
import org.springframework.stereotype.Component;

/** 交互入口复核原对象和新引用；不以计划权限代替资产、组织和属地范围。 */
@Component
class PlanReferences {
    private static final int MIN_SWITCH_GROUP_MEMBERS = 2;

    static final String EDIT = "inspection:plan:edit",
            VIEW = "inspection:task:view",
            PLAN = "INSP_PLAN",
            TASK = "INSP_TASK";
    private final InspectionAccess access;
    private final InspectionDirectory directory;
    private final InspectionTargets targets;
    private final OrgPostReferenceApi posts;
    private final InspectionAssetApi assets;
    private final Checkpoints points;

    PlanReferences(
            InspectionAccess access,
            InspectionDirectory directory,
            InspectionTargets targets,
            OrgPostReferenceApi posts,
            InspectionAssetApi assets,
            Checkpoints points) {
        this.points = points;
        this.access = access;
        this.directory = directory;
        this.targets = targets;
        this.posts = posts;
        this.assets = assets;
    }

    void unit(UUID id, UUID owner) {
        var location = directory.location(id, true);
        if (!"UNIT".equals(location.nodeType()) || !owner.equals(location.effectiveOwnerOrgId()))
            throw invalid();
    }

    TaskTarget capture(PlanDefinition d) {
        access.require(EDIT);
        access.owner(PLAN, d.ownerOrgId(), true);
        access.owner(PLAN, d.ownerOrgId(), false);
        directory.org(d.ownerOrgId(), true, false);
        if (!d.code().equals(d.code().strip())
                || (d.execOrgId() == null) == (d.execPostId() == null)
                || (d.execPostId() == null) != (d.execPostOrgId() == null)) throw invalid();
        if (d.unitId() != null) unit(d.unitId(), d.ownerOrgId());
        if (d.execOrgId() != null) directory.org(d.execOrgId(), true, true);
        else {
            directory.org(d.execPostOrgId(), true, false);
            if (!posts.lockActive(d.execPostId(), d.execPostOrgId())) throw missing();
        }
        if (d.targetKind() != PlanTarget.SWITCH
                && (d.switchCheckpointId() != null || d.switchCheckpointVersion() != null))
            throw invalid();
        return switch (d.targetKind()) {
            case ROUTE -> {
                var r = targets.planRoute(d.targetId(), d.targetVersion(), d.nfcRequired());
                if (r.layer() != d.layer() || !r.ownerOrgId().equals(d.ownerOrgId()))
                    throw invalid();
                var stops =
                        r.points().stream()
                                .map(
                                        p ->
                                                stop(
                                                        p.seq(),
                                                        p.id(),
                                                        p.checkpoint(),
                                                        p.minSecFromPrev(),
                                                        machines(p.equipments(), d)))
                                .toList();
                yield new TaskTarget(
                        r.code(), r.name(), r.teamOrgId(), r.minPointIntervalSec(), stops);
            }
            case OBJ_GROUP -> {
                var g = targets.planGroup(d.targetId(), d.targetVersion(), d.nfcRequired());
                if (g.layer() != d.layer() || !g.ownerOrgId().equals(d.ownerOrgId()))
                    throw invalid();
                var s = stop(1, null, g.checkpoint(), null, machines(g.equipments(), d));
                yield new TaskTarget(g.code(), g.name(), null, null, List.of(s));
            }
            case SWITCH -> {
                var g = assets.lockVisibleGroup(d.targetId());
                if (g.group().version() != d.targetVersion()) throw changed();
                version(d.switchCheckpointId(), d.switchCheckpointVersion());
                var point =
                        d.switchCheckpointId() == null
                                ? null
                                : points.read(d.switchCheckpointId(), false, true);
                if (point != null
                        && (!point.enabled()
                                || point.version() != d.switchCheckpointVersion()
                                || !point.ownerOrgId().equals(d.ownerOrgId())
                                || g.members().stream()
                                        .noneMatch(e -> point.locationId().equals(e.locationId()))))
                    throw invalid();
                if (d.nfcRequired() && (point == null || !point.bound())
                        || !Objects.equals(d.unitId(), g.group().unitId())
                        || g.members().size() < MIN_SWITCH_GROUP_MEMBERS) throw invalid();
                var members = g.members().stream().map(e -> machine(e, d)).toList();
                yield new TaskTarget(
                        g.group().code(),
                        g.group().name(),
                        null,
                        null,
                        List.of(stop(1, null, point, null, members)));
            }
        };
    }

    private List<TaskEquipment> machines(List<EquipmentChoice> members, PlanDefinition d) {
        return members.stream()
                .map(e -> machine(access.equipment.get(e.equipmentId()), d))
                .toList();
    }

    private TaskEquipment machine(EquipmentRef e, PlanDefinition d) {
        if (d.unitId() != null && !d.unitId().equals(e.unitId())) throw invalid();
        if (e.locationId() != null) access.checker.requireRead("ASSET_LOCATION", e.locationId());
        if (e.unitId() != null) access.checker.requireRead("ASSET_LOCATION", e.unitId());
        return new TaskEquipment(
                choice(e),
                e.locationId(),
                e.unitId(),
                e.specialtyCode(),
                e.domainCode(),
                d.targetKind() == PlanTarget.SWITCH
                        ? assets.lockInstallation(e.id(), e.locationId())
                        : null);
    }

    private TaskStop stop(
            int seq, UUID point, CheckpointView p, Integer min, List<TaskEquipment> machines) {
        if (p == null)
            return new TaskStop(seq, point, null, null, null, null, null, null, min, machines);
        return new TaskStop(
                seq,
                point,
                p.id(),
                p.version(),
                p.code(),
                p.name(),
                p.locationId(),
                p.ownerOrgId(),
                min,
                machines);
    }

    private boolean canRead(String type, UUID id) {
        return id == null || access.checker.canRead(type, id);
    }

    boolean visible(PlanDefinition d, TaskTarget target) {
        if (!canRead("ORG_UNIT", d.ownerOrgId())
                || !canRead("ORG_UNIT", d.execOrgId())
                || !canRead("ORG_UNIT", d.execPostOrgId())
                || !canRead("ORG_UNIT", target.teamOrgId())
                || !canRead("ASSET_LOCATION", d.unitId())) return false;
        if (d.execPostId() != null && !posts.belongsTo(d.execPostId(), d.execPostOrgId()))
            return false;
        if (d.targetKind() == PlanTarget.SWITCH) {
            if (!assets.groupAt(d.targetId(), d.unitId())
                    || d.unitId() == null
                            && !access.scope("ASSET_LOCATION", false).allOrganizations())
                return false;
        } else if (!canRead(d.targetKind() == PlanTarget.ROUTE ? ROUTE : GROUP, d.targetId()))
            return false;
        var scope = access.scope(EQUIP, false);
        for (var stop : target.stops()) {
            if (stop.checkpointId() != null
                    && (!directory.visiblePoint(stop.checkpointId())
                            || !canRead("ASSET_LOCATION", stop.locationId())
                            || !access.scope(POINT, false).includes(stop.ownerOrgId())))
                return false;
            for (var ref : stop.equipment()) {
                var m = ref.machine();
                var original =
                        new DocumentScope(
                                m.ownerOrgId() == null ? Set.of() : Set.of(m.ownerOrgId()),
                                ref.specialtyCode(),
                                ref.domainCode(),
                                true,
                                true,
                                true);
                if (!scope.includesDocument(null, original, false)
                        || !canRead(EQUIP, m.equipmentId())
                        || !canRead("ASSET_LOCATION", ref.locationId())
                        || !canRead("ASSET_LOCATION", ref.unitId())) return false;
            }
        }
        return true;
    }
}

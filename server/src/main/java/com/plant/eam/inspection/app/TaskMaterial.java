package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.api.PlanModel.*;
import static com.plant.eam.inspection.domain.InspectionErrors.TARGET;

import com.plant.eam.asset.api.InspectionAssetApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.inspection.domain.CheckRules;
import com.plant.eam.org.api.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 调度不借用用户身份。只在计划行锁之后按已确认的完整来源集合复核，不从客户端接受快照。 */
@Component
@NoDataScope(reason = "只按已锁日常计划的精确目标、版本和成员引用重读；不提供外部查询")
class TaskMaterial {
    private final JdbcTemplate db;
    private final InspectionAssetApi assets;
    private final OrgUnitReferenceApi organizations;
    private final OrgPostReferenceApi posts;
    private final OrgQueryApi org;
    private final CheckItemStore items;
    private final CheckCatalog catalog;

    TaskMaterial(
            JdbcTemplate db,
            InspectionAssetApi assets,
            OrgUnitReferenceApi organizations,
            OrgPostReferenceApi posts,
            OrgQueryApi org,
            CheckItemStore items,
            CheckCatalog catalog) {
        this.db = db;
        this.assets = assets;
        this.organizations = organizations;
        this.posts = posts;
        this.org = org;
        this.items = items;
        this.catalog = catalog;
    }

    private static void require(boolean condition) {
        if (!condition) throw new BizException(TARGET);
    }

    private void team(UUID id) {
        if (id != null) require(organizations.lockActive(id) && org.hasType(id, "TEAM"));
    }

    void verify(PlanDefinition d, TaskTarget target, boolean issued) {
        require(organizations.lockActive(d.ownerOrgId()));
        team(d.execOrgId());
        team(target.teamOrgId());
        if (d.execPostId() != null)
            require(
                    organizations.lockActive(d.execPostOrgId())
                            && posts.lockActive(d.execPostId(), d.execPostOrgId()));
        if (d.unitId() != null) require(assets.lockLocation(d.unitId(), d.ownerOrgId(), true));
        switch (d.targetKind()) {
            case ROUTE ->
                    require(
                            !db.queryForList(
                                            """
                                            select id from inspection.route where id=? and (version=? or (? and version>?))
                                            and enabled and owner_org_id=?
                                            and layer=? and team_org_id=? for share
                                            """,
                                            UUID.class,
                                            d.targetId(),
                                            d.targetVersion(),
                                            issued,
                                            d.targetVersion(),
                                            d.ownerOrgId(),
                                            d.layer().name(),
                                            target.teamOrgId())
                                    .isEmpty());
            case OBJ_GROUP ->
                    require(
                            !db.queryForList(
                                            """
                                            select id from inspection.obj_group where id=? and (version=? or (? and version>?))
                                            and enabled and owner_org_id=?
                                            and layer=? for share
                                            """,
                                            UUID.class,
                                            d.targetId(),
                                            d.targetVersion(),
                                            issued,
                                            d.targetVersion(),
                                            d.ownerOrgId(),
                                            d.layer().name())
                                    .isEmpty());
            case SWITCH ->
                    require(
                            assets.lockGroup(
                                    d.targetId(),
                                    d.targetVersion(),
                                    d.unitId(),
                                    target.stops().getFirst().equipment().stream()
                                            .map(m -> m.machine().equipmentId())
                                            .toList()));
        }
        for (var stop : target.stops()) {
            if (stop.checkpointId() == null) {
                require(!d.nfcRequired());
                continue;
            }
            if (!issued)
                require(
                        !db.queryForList(
                                        """
                                    select id from inspection.checkpoint where id=? and version=? and enabled and location_id=?
                                    and owner_org_id=? and (not ? or nfc_uid is not null) for share
                                    """,
                                        UUID.class,
                                        stop.checkpointId(),
                                        stop.checkpointVersion(),
                                        stop.locationId(),
                                        stop.ownerOrgId(),
                                        d.nfcRequired())
                                .isEmpty());
            require(assets.lockLocation(stop.locationId(), stop.ownerOrgId(), false));
        }
    }

    // 生成时目标版本必须完全相等。保留的已排任务只复查当前归属、有效性和原点位，
    // 从不读取新版路线成员。实物地点、分类及原域变化时，即便本人能跨属地查看也撤回。
    List<TaskEquipment> current(
            ExecutionStore.Task task,
            ExecutionStore store,
            Map<TaskEquipment, TaskEquipment> refreshed) {
        verify(task.plan(), task.snapshot().target(), true);
        var byId = new LinkedHashMap<UUID, TaskEquipment>();
        for (var stop : task.snapshot().target().stops()) {
            var point = task.points().get(stop.seq());
            store.requirePoint(task, stop.seq(), point == null ? null : point.id());
            if (task.plan().nfcRequired()) require(point != null && point.tag() != null);
            for (var original : stop.equipment()) {
                var current = refreshed.computeIfAbsent(original, this::refresh);
                var id = current.machine().equipmentId();
                var previous = byId.putIfAbsent(id, current);
                require(
                        (previous == null || current.equals(previous))
                                && !task.items(id).isEmpty());
            }
        }
        require(!byId.isEmpty());
        return List.copyOf(byId.values());
    }

    static InspectionAssetApi.Machine reference(TaskEquipment m) {
        var e = m.machine();
        return new InspectionAssetApi.Machine(
                e.equipmentId(),
                e.ownerOrgId(),
                m.locationId(),
                m.unitId(),
                e.classId(),
                m.domainCode(),
                m.specialtyCode(),
                e.equipCode(),
                e.name(),
                e.tagNo());
    }

    TaskEquipment refresh(TaskEquipment m) {
        var e = m.machine();
        if (m.installationId() != null)
            require(
                    m.installationId()
                            .equals(assets.lockInstallation(e.equipmentId(), m.locationId())));
        var use = assets.lockUse(reference(m)).orElseThrow(() -> new BizException(TARGET));
        var machine =
                new EquipmentChoice(
                        e.equipmentId(),
                        e.equipCode(),
                        e.name(),
                        e.tagNo(),
                        e.classId(),
                        e.ownerOrgId(),
                        use.state(),
                        use.version());
        return new TaskEquipment(
                machine,
                m.locationId(),
                m.unitId(),
                m.specialtyCode(),
                m.domainCode(),
                m.installationId());
    }

    private TaskChecks checks(PlanDefinition d, EquipmentChoice machine) {
        if (d.targetKind() == PlanTarget.SWITCH)
            return new TaskChecks(machine.equipmentId(), null, List.of());
        var rows =
                items.local(machine.equipmentId()).stream()
                        .filter(i -> i.item().enabled() && i.item().layer() == d.layer())
                        .toList();
        require(!rows.isEmpty());
        for (var item : rows) catalog.validate(item.item(), true);
        String skip = "UNDER_REPAIR".equals(machine.useStatus()) ? "UNDER_REPAIR" : null;
        return new TaskChecks(machine.equipmentId(), skip, rows);
    }

    TaskSnapshot freeze(PlanStore.Plan plan, List<String> shifts) {
        var d = plan.definition();
        var target = plan.target();
        verify(d, target, false);
        var machines = new LinkedHashMap<UUID, TaskEquipment>();
        var stops = new ArrayList<TaskStop>();
        for (var s : target.stops()) {
            var equipment =
                    s.equipment().stream()
                            .map(
                                    m ->
                                            machines.computeIfAbsent(
                                                    m.machine().equipmentId(), id -> refresh(m)))
                            .toList();
            stops.add(
                    new TaskStop(
                            s.seq(),
                            s.routePointId(),
                            s.checkpointId(),
                            s.checkpointVersion(),
                            s.code(),
                            s.name(),
                            s.locationId(),
                            s.ownerOrgId(),
                            s.minSecFromPrev(),
                            equipment));
        }
        var checks = machines.values().stream().map(m -> checks(d, m.machine())).toList();
        var options = catalog.options();
        if (checks.stream()
                .flatMap(c -> c.items().stream())
                .anyMatch(
                        i ->
                                i.item().itemType() == CheckType.OBSERVE
                                        && i.item().phenomena().isEmpty())) {
            require(!options.phenomena().isEmpty());
            for (var option : options.phenomena()) require(option.defaultLevel() != null);
        }
        return new TaskSnapshot(
                d,
                new TaskTarget(
                        target.code(),
                        target.name(),
                        target.teamOrgId(),
                        target.minPointIntervalSec(),
                        List.copyOf(stops)),
                checks,
                options,
                shifts);
    }

    static void requireRisk(TaskSnapshot snapshot, UUID equipment, UUID item, String content) {
        require(equipment != null && item != null && content != null);
        require(
                snapshot.checks().stream()
                        .filter(c -> equipment.equals(c.equipmentId()))
                        .flatMap(c -> c.items().stream())
                        .anyMatch(
                                c ->
                                        item.equals(c.id())
                                                && c.item().enabled()
                                                && content.equals(c.item().name())));
    }

    static int count(TaskSnapshot snapshot) {
        var byMachine = new HashMap<UUID, List<CheckItem>>();
        for (var c : snapshot.checks()) byMachine.put(c.equipmentId(), c.items());
        int total = 0;
        for (var s : snapshot.target().stops()) {
            for (var m : s.equipment()) {
                for (var c : byMachine.get(m.machine().equipmentId())) {
                    var i = c.item();
                    if (CheckRules.applies(
                            i.enabled(), i.applicableStates(), m.machine().useStatus()))
                        total += Math.max(1, i.points().size());
                }
            }
        }
        return total;
    }
}

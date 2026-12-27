package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.app.InspectionDirectory.save;

import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.inspection.api.PlanModel;
import com.plant.eam.inspection.domain.CheckRules;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

@Service
@Transactional(readOnly = true)
@NoDataScope(reason = "父记录按当前 INSP_ROUTE / INSP_OBJ_GROUP 读写授权，逐点、逐机及组织另验范围，成员仅按锁定父版本保存")
public class InspectionTargets {
    private final InspectionDirectory directory;
    private final InspectionAccess access;
    private final InspectionReceipts receipts;
    private final Checkpoints points;
    private final JdbcTemplate db;
    private final Ids ids;

    InspectionTargets(
            InspectionDirectory directory,
            InspectionAccess access,
            InspectionReceipts receipts,
            Checkpoints points,
            JdbcTemplate db,
            Ids ids) {
        this.directory = directory;
        this.access = access;
        this.receipts = receipts;
        this.points = points;
        this.db = db;
        this.ids = ids;
    }

    public PageResult<RouteView> routes(String q, Boolean enabled, int page, int size) {
        return directory.list(ROUTE, false, q, enabled, page, size, this::route);
    }

    public PageResult<GroupView> groups(String q, Boolean enabled, int page, int size) {
        return directory.list(GROUP, false, q, enabled, page, size, this::group);
    }

    public RouteView route(UUID id) {
        access.require(ROUTES);
        return routeAt(id, false);
    }

    public GroupView group(UUID id) {
        access.require(ROUTES);
        return groupAt(id, false);
    }

    public List<StopView> stops(UUID id, int version) {
        var route = route(id);
        if (route.version() != version) throw changed();
        return route.points();
    }

    public List<EquipmentChoice> members(UUID id, int version, UUID pointId) {
        return stops(id, version).stream()
                .filter(p -> p.id().equals(pointId))
                .findFirst()
                .orElseThrow(InspectionAccess::missing)
                .equipments();
    }

    private record Header(
            int version,
            String code,
            String name,
            Layer layer,
            UUID owner,
            boolean enabled,
            UUID reference,
            Integer seconds) {}

    private record Stop(UUID id, int seq, UUID checkpoint, Integer seconds) {}

    private Header header(UUID id, boolean route) {
        String type = route ? ROUTE : GROUP;
        directory.check(type, id, false);
        var h =
                route
                        ? db.query(
                                """
                                select version,code,name,layer,owner_org_id,enabled,team_org_id,min_point_interval_sec from inspection.route where id=?
                                """,
                                (r, n) ->
                                        new Header(
                                                r.getInt(1),
                                                r.getString(2),
                                                r.getString(3),
                                                Layer.valueOf(r.getString(4)),
                                                r.getObject(5, UUID.class),
                                                r.getBoolean(6),
                                                r.getObject(7, UUID.class),
                                                r.getObject(8, Integer.class)),
                                id)
                        : db.query(
                                """
                                select version,code,name,layer,owner_org_id,enabled,checkpoint_id from inspection.obj_group where id=?
                                """,
                                (r, n) ->
                                        new Header(
                                                r.getInt(1),
                                                r.getString(2),
                                                r.getString(3),
                                                Layer.valueOf(r.getString(4)),
                                                r.getObject(5, UUID.class),
                                                r.getBoolean(6),
                                                r.getObject(7, UUID.class),
                                                null),
                                id);
        var found = h.stream().findFirst().orElseThrow(InspectionAccess::missing);
        access.owner(type, found.owner(), false);
        return found;
    }

    private List<String> actions(String type, UUID owner) {
        return directory.writable(type, owner) ? List.of("edit") : List.of();
    }

    private List<EquipmentChoice> equipment(List<UUID> ids, boolean lock) {
        if (ids.isEmpty()) throw CheckRules.invalid();
        return ids.stream()
                .map(id -> choice(lock ? access.locks.lockEquipment(id) : access.equipment.get(id)))
                .toList();
    }

    private CheckpointView point(UUID id, boolean lock) {
        var p = points.read(id, false, lock);
        if (lock && !p.enabled()) throw changed();
        return p;
    }

    private RouteView routeAt(UUID id, boolean lock) {
        var h = header(id, true);
        directory.org(h.owner(), lock, false);
        var team = directory.org(h.reference(), lock, true);
        var stops =
                db.query(
                        """
                        select id,seq,checkpoint_id,min_sec_from_prev from inspection.route_point
                        where route_id=? and route_version=? order by seq
                        """,
                        (r, n) ->
                                new Stop(
                                        r.getObject(1, UUID.class),
                                        r.getInt(2),
                                        r.getObject(3, UUID.class),
                                        r.getObject(4, Integer.class)),
                        id,
                        h.version());
        if (stops.isEmpty()) throw changed();
        var views = new ArrayList<StopView>();
        for (var s : stops) {
            var machines =
                    db.queryForList(
                            "select equipment_id from inspection.route_point_equipment where"
                                    + " route_point_id=? order by seq",
                            UUID.class,
                            s.id());
            views.add(
                    new StopView(
                            s.id(),
                            s.seq(),
                            point(s.checkpoint(), lock),
                            s.seconds(),
                            equipment(machines, lock)));
        }
        if (!h.equals(header(id, true))) throw changed();
        return new RouteView(
                id,
                h.version(),
                h.code(),
                h.name(),
                h.layer(),
                h.owner(),
                team.id(),
                team.name(),
                h.seconds(),
                h.enabled(),
                List.copyOf(views),
                actions(ROUTE, h.owner()));
    }

    private GroupView groupAt(UUID id, boolean lock) {
        var h = header(id, false);
        directory.org(h.owner(), lock, false);
        var machines =
                db.queryForList(
                        "select equipment_id from inspection.obj_group_equipment where group_id=?"
                                + " and group_version=? order by seq",
                        UUID.class,
                        id,
                        h.version());
        var group =
                new GroupView(
                        id,
                        h.version(),
                        h.code(),
                        h.name(),
                        h.layer(),
                        h.owner(),
                        h.reference() == null ? null : point(h.reference(), lock),
                        h.enabled(),
                        equipment(machines, lock),
                        actions(GROUP, h.owner()));
        if (!h.equals(header(id, false))) throw changed();
        return group;
    }

    /** 计划创建或重排必须继续在本事务内保存快照。此入口不提供后台身份。 */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public RouteView lockRoute(UUID id, int version, boolean nfcRequired) {
        access.require(ROUTES);
        directory.lock(ROUTE, id);
        return requiredRoute(id, version, nfcRequired);
    }

    private RouteView requiredRoute(UUID id, int version, boolean nfcRequired) {
        var target = routeAt(id, true);
        if (target.version() != version
                || !target.enabled()
                || nfcRequired && target.points().stream().anyMatch(p -> !p.checkpoint().bound()))
            throw changed();
        return target;
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public GroupView lockGroup(UUID id, int version, boolean nfcRequired) {
        access.require(ROUTES);
        directory.lock(GROUP, id);
        return requiredGroup(id, version, nfcRequired);
    }

    private GroupView requiredGroup(UUID id, int version, boolean nfcRequired) {
        var target = groupAt(id, true);
        if (target.version() != version
                || !target.enabled()
                || nfcRequired && (target.checkpoint() == null || !target.checkpoint().bound()))
            throw changed();
        return target;
    }

    // 计划只引用成熟版本，锁内读取沿用同一目标与成员校验，不授路线写权限。
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public RouteView planRoute(UUID id, int version, boolean nfc) {
        access.require(PlanReferences.EDIT);
        directory.check(ROUTE, id, false);
        db.queryForObject("select id from inspection.route where id=? for share", UUID.class, id);
        return requiredRoute(id, version, nfc);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public GroupView planGroup(UUID id, int version, boolean nfc) {
        access.require(PlanReferences.EDIT);
        directory.check(GROUP, id, false);
        db.queryForObject(
                "select id from inspection.obj_group where id=? for share", UUID.class, id);
        return requiredGroup(id, version, nfc);
    }

    public PageResult<PlanModel.TargetChoice> planTargets(
            PlanModel.PlanTarget kind, String q, int page, int size) {
        if (kind == PlanModel.PlanTarget.SWITCH) throw bad();
        boolean route = kind == PlanModel.PlanTarget.ROUTE;
        return directory.list(
                route ? ROUTE : GROUP,
                false,
                q,
                true,
                page,
                size,
                id -> {
                    var h = header(id, route);
                    return new PlanModel.TargetChoice(
                            id, h.version(), h.code(), h.name(), h.layer(), h.owner());
                },
                PlanReferences.EDIT);
    }

    private void references(
            String type,
            UUID owner,
            UUID team,
            List<UUID> checkpoints,
            List<UUID> machines,
            boolean enabled) {
        access.owner(type, owner, true);
        access.owner(type, owner, false);
        directory.org(owner, enabled, false);
        if (team != null) directory.org(team, enabled, true);
        checkpoints.stream().distinct().sorted().forEach(id -> point(id, enabled));
        machines.stream().distinct().sorted().forEach(id -> access.locks.lockEquipment(id));
    }

    private void complete(
            String type,
            UUID id,
            InspectionReceipts.Request request,
            OffsetDateTime now,
            int version,
            Object before,
            Object result) {
        receipts.finish(request, id, version, now);
        access.record(
                ROUTE.equals(type) ? "route.save" : "group.save",
                type,
                id,
                request.actor(),
                before == null
                        ? Map.of("after", result)
                        : Map.of("before", before, "after", result));
        access.guard(
                request.actor(),
                ROUTES,
                () -> {
                    directory.check(type, id, true);
                    if (!directory.visible(type, id)) throw missing();
                });
    }

    @Transactional
    public RouteView writeRoute(UUID id, RouteWrite body, UUID key) {
        version(id, body.version());
        var user = access.require(ROUTES);
        var request = receipts.request(key, user, "route", id, body);
        if (request.replay() != null) {
            var replay = request.replay();
            directory.lock(ROUTE, replay.id());
            var result = route(replay.id());
            if (result.version() != replay.version()) throw changed();
            return result;
        }
        if (id != null) directory.lock(ROUTE, id);
        var before = id == null ? null : route(id);
        if (before != null && body.version() != before.version()) throw changed();
        var checkpoints = body.points().stream().map(RouteStop::checkpointId).toList();
        body.points().forEach(s -> CheckRules.unique(s.equipmentIds()));
        references(
                ROUTE,
                body.ownerOrgId(),
                body.teamOrgId(),
                checkpoints,
                body.points().stream().flatMap(s -> s.equipmentIds().stream()).toList(),
                body.enabled());
        var target = id == null ? ids.newId() : id;
        int revision = id == null ? 0 : before.version() + 1;
        var now = access.now();
        if (id == null)
            save(
                    () ->
                            db.update(
                                    """
                                    insert into inspection.route(id,created_at,created_by,code,name,layer,owner_org_id,team_org_id,min_point_interval_sec,enabled)
                                    values(?,?,?,?,?,?,?,?,?,?)
                                    """,
                                    target,
                                    now,
                                    user.userId(),
                                    body.code(),
                                    body.name(),
                                    body.layer().name(),
                                    body.ownerOrgId(),
                                    body.teamOrgId(),
                                    body.minPointIntervalSec(),
                                    body.enabled()));
        else
            save(
                    () ->
                            db.update(
                                    """
                                    update inspection.route set updated_at=?,updated_by=?,code=?,name=?,layer=?,owner_org_id=?,team_org_id=?,
                                    min_point_interval_sec=?,enabled=?,version=version+1 where id=? and version=?
                                    """,
                                    now,
                                    user.userId(),
                                    body.code(),
                                    body.name(),
                                    body.layer().name(),
                                    body.ownerOrgId(),
                                    body.teamOrgId(),
                                    body.minPointIntervalSec(),
                                    body.enabled(),
                                    id,
                                    body.version()));
        int seq = 0;
        for (var p : body.points()) {
            UUID stop = ids.newId();
            written(
                    db.update(
                            """
                            insert into inspection.route_point(id,created_at,created_by,route_id,route_version,seq,checkpoint_id,min_sec_from_prev)
                            values(?,?,?,?,?,?,?,?)
                            """,
                            stop,
                            now,
                            user.userId(),
                            target,
                            revision,
                            ++seq,
                            p.checkpointId(),
                            p.minSecFromPrev()));
            int index = 0;
            for (var e : p.equipmentIds())
                written(
                        db.update(
                                """
                                insert into inspection.route_point_equipment(id,created_at,created_by,route_point_id,equipment_id,seq)
                                values(?,?,?,?,?,?)
                                """,
                                ids.newId(),
                                now,
                                user.userId(),
                                stop,
                                e,
                                ++index));
        }
        var result = route(target);
        complete(ROUTE, target, request, now, revision, before, result);
        return result;
    }

    @Transactional
    public GroupView writeGroup(UUID id, GroupWrite body, UUID key) {
        version(id, body.version());
        var user = access.require(ROUTES);
        var request = receipts.request(key, user, "group", id, body);
        if (request.replay() != null) {
            var replay = request.replay();
            directory.lock(GROUP, replay.id());
            var result = group(replay.id());
            if (result.version() != replay.version()) throw changed();
            return result;
        }
        if (id != null) directory.lock(GROUP, id);
        var before = id == null ? null : group(id);
        if (before != null && body.version() != before.version()) throw changed();
        if (body.layer() == Layer.PATROL) throw CheckRules.invalid();
        CheckRules.unique(body.equipmentIds());
        references(
                GROUP,
                body.ownerOrgId(),
                null,
                body.checkpointId() == null ? List.of() : List.of(body.checkpointId()),
                body.equipmentIds(),
                body.enabled());
        var target = id == null ? ids.newId() : id;
        int revision = id == null ? 0 : before.version() + 1;
        var now = access.now();
        if (id == null)
            save(
                    () ->
                            db.update(
                                    """
                                    insert into inspection.obj_group(id,created_at,created_by,code,name,layer,owner_org_id,checkpoint_id,enabled)
                                    values(?,?,?,?,?,?,?,?,?)
                                    """,
                                    target,
                                    now,
                                    user.userId(),
                                    body.code(),
                                    body.name(),
                                    body.layer().name(),
                                    body.ownerOrgId(),
                                    body.checkpointId(),
                                    body.enabled()));
        else
            save(
                    () ->
                            db.update(
                                    """
                                    update inspection.obj_group set updated_at=?,updated_by=?,code=?,name=?,layer=?,owner_org_id=?,checkpoint_id=?,
                                    enabled=?,version=version+1 where id=? and version=?
                                    """,
                                    now,
                                    user.userId(),
                                    body.code(),
                                    body.name(),
                                    body.layer().name(),
                                    body.ownerOrgId(),
                                    body.checkpointId(),
                                    body.enabled(),
                                    id,
                                    body.version()));
        int seq = 0;
        for (var e : body.equipmentIds())
            written(
                    db.update(
                            """
                            insert into inspection.obj_group_equipment(group_id,group_version,equipment_id,seq) values(?,?,?,?)
                            """,
                            target,
                            revision,
                            e,
                            ++seq));
        var result = group(target);
        complete(GROUP, target, request, now, revision, before, result);
        return result;
    }
}

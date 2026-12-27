package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.app.InspectionDirectory.save;

import com.plant.eam.common.*;
import com.plant.eam.common.security.*;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

@Service
@NoDataScope(reason = "当前打卡点按 INSP_CHECKPOINT 及 ASSET_LOCATION 复核。NFC 只允许在线持权、在册受控终端，不从 Web 接收 UID")
@Transactional(readOnly = true)
public class Checkpoints {
    private final InspectionDirectory directory;
    private final InspectionAccess access;
    private final InspectionReceipts receipts;
    private final JdbcTemplate db;
    private final Ids ids;

    Checkpoints(
            InspectionDirectory directory,
            InspectionAccess access,
            InspectionReceipts receipts,
            JdbcTemplate db,
            Ids ids) {
        this.directory = directory;
        this.access = access;
        this.receipts = receipts;
        this.db = db;
        this.ids = ids;
    }

    @Transactional
    public PageResult<CheckpointView> list(
            boolean mobile, String q, Boolean enabled, int page, int size) {
        return directory.list(POINT, mobile, q, enabled, page, size, id -> read(id, mobile, false));
    }

    public CheckpointView get(UUID id) {
        access.require(ROUTES);
        return read(id, false, false);
    }

    private record Point(
            int version,
            String code,
            String name,
            UUID location,
            UUID owner,
            boolean enabled,
            boolean bound,
            OffsetDateTime at) {}

    CheckpointView read(UUID id, boolean mobile, boolean reference) {
        directory.check(POINT, id, mobile);
        if (reference)
            db.queryForObject(
                    "select id from inspection.checkpoint where id=? for share", UUID.class, id);
        var point =
                db
                        .query(
                                """
                                select version,code,name,location_id,owner_org_id,enabled,nfc_uid is not null,nfc_bound_at
                                from inspection.checkpoint where id=?
                                """,
                                (r, n) ->
                                        new Point(
                                                r.getInt(1),
                                                r.getString(2),
                                                r.getString(3),
                                                r.getObject(4, UUID.class),
                                                r.getObject(5, UUID.class),
                                                r.getBoolean(6),
                                                r.getBoolean(7),
                                                r.getObject(8, OffsetDateTime.class)),
                                id)
                        .stream()
                        .findFirst()
                        .orElseThrow(InspectionAccess::missing);
        var location = directory.location(point.location(), reference);
        if (!point.owner().equals(location.effectiveOwnerOrgId())) throw missing();
        directory.check(POINT, id, mobile);
        var actions =
                mobile
                        ? (point.enabled() ? List.of("bind-nfc") : List.<String>of())
                        : (directory.writable(POINT, point.owner())
                                ? List.of("edit")
                                : List.<String>of());
        return new CheckpointView(
                id,
                point.version(),
                point.code(),
                point.name(),
                point.location(),
                location.name(),
                point.owner(),
                point.enabled(),
                point.bound(),
                point.at(),
                actions);
    }

    @Transactional
    public CheckpointView write(UUID id, CheckpointWrite body, UUID key) {
        version(id, body.version());
        var user = access.require(ROUTES);
        var request = receipts.request(key, user, "checkpoint", id, body);
        var target =
                request.replay() != null ? request.replay().id() : id == null ? ids.newId() : id;
        if (id != null || request.replay() != null) directory.lock(POINT, target);
        var before = id == null && request.replay() == null ? null : get(target);
        if (request.replay() != null) {
            if (before.version() != request.replay().version()) throw changed();
            return before;
        }
        var loc = directory.location(body.locationId(), true);
        var owner = loc.effectiveOwnerOrgId();
        access.owner(POINT, owner, true);
        access.owner(POINT, owner, false);
        if (before != null && before.version() != body.version()) throw changed();
        if (before != null && before.bound() && !before.locationId().equals(loc.id()))
            throw changed();
        var now = access.now();
        if (id == null)
            save(
                    () ->
                            db.update(
                                    """
                                    insert into inspection.checkpoint(id,created_at,created_by,code,name,location_id,owner_org_id,enabled)
                                    values(?,?,?,?,?,?,?,?)
                                    """,
                                    target,
                                    now,
                                    user.userId(),
                                    body.code(),
                                    body.name(),
                                    loc.id(),
                                    owner,
                                    body.enabled()));
        else
            save(
                    () ->
                            db.update(
                                    """
                                    update inspection.checkpoint set updated_at=?,updated_by=?,code=?,name=?,location_id=?,owner_org_id=?,enabled=?,version=version+1
                                    where id=? and version=?
                                    """,
                                    now,
                                    user.userId(),
                                    body.code(),
                                    body.name(),
                                    loc.id(),
                                    owner,
                                    body.enabled(),
                                    id,
                                    body.version()));
        var result = get(target);
        receipts.finish(request, target, result.version(), now);
        access.record(
                "checkpoint.save",
                POINT,
                target,
                user,
                before == null
                        ? Map.of("after", result)
                        : Map.of("before", before, "after", result));
        access.guard(
                user,
                ROUTES,
                () -> {
                    directory.check(POINT, target, true);
                    directory.location(loc.id(), false);
                });
        return result;
    }

    @Transactional
    public TagBound bind(UUID id, BindTagRequest body) {
        var user = access.mobile();
        String uid = body.uid().toUpperCase(Locale.ROOT);
        directory.lock(POINT, id);
        var point = read(id, true, true);
        var request = receipts.request(body.opId(), user, "bind-nfc", id, body.version(), uid);
        if (request.replay() != null)
            return new TagBound(id, body.opId(), request.replay().version(), request.replay().at());
        if (!point.enabled() || body.version() != point.version()) throw changed();
        var now = access.now();
        save(
                () ->
                        db.update(
                                """
                                update inspection.checkpoint set nfc_uid=?,nfc_bound_at=?,nfc_bound_by=?,updated_at=?,updated_by=?,version=version+1
                                where id=? and version=? and enabled and nfc_uid is distinct from ?
                                """,
                                uid,
                                now,
                                user.userId(),
                                now,
                                user.userId(),
                                id,
                                body.version(),
                                uid));
        var result = new TagBound(id, body.opId(), point.version() + 1, now);
        receipts.finish(request, id, result.version(), now);
        access.record(
                "checkpoint.bind",
                POINT,
                id,
                user,
                Map.of("replaced", point.bound(), "deviceId", user.deviceId(), "result", result));
        access.guard(
                user,
                BIND,
                () -> {
                    if (user != access.mobile()) throw denied();
                    directory.check(POINT, id, true);
                    directory.location(point.locationId(), false);
                });
        return result;
    }
}

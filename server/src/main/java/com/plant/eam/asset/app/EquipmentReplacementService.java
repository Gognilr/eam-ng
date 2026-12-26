package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import jakarta.validation.constraints.*;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Q-642 一个换装原件下两项独立核准的专业动作。只允许同事务一起办理。 */
@Service
@Transactional
public class EquipmentReplacementService {
    private final JdbcTemplate db;
    private final EquipmentChangeApplyService changes;
    private final EquipmentChangeQueryApi queries;
    private final EquipmentChangeActions actions;
    private final DataScopeChecker access;
    private final ObjectMapper mapper;

    public EquipmentReplacementService(
            JdbcTemplate db,
            EquipmentChangeApplyService changes,
            EquipmentChangeQueryApi queries,
            EquipmentChangeActions actions,
            DataScopeChecker access,
            ObjectMapper mapper) {
        this.db = db;
        this.changes = changes;
        this.queries = queries;
        this.actions = actions;
        this.access = access;
        this.mapper = mapper;
    }

    public record ReplacementInput(
            @NotNull UUID originalId,
            @NotNull UUID replacementId,
            @NotNull UUID locationId,
            @NotNull @Min(0) Integer originalVersion,
            @NotNull @Min(0) Integer replacementVersion,
            @NotBlank @Size(max = 500) String reason) {}

    public record ReplacementExecution(
            @NotNull @Min(0) Integer removeVersion,
            @NotNull @Min(0) Integer installVersion,
            @NotNull OffsetDateTime executedAt) {}

    public record ReplacementView(
            UUID removeId,
            UUID installId,
            String removeNo,
            String installNo,
            String originalCode,
            String replacementCode,
            UUID locationId,
            int removeVersion,
            int installVersion,
            String removeStatus,
            String installStatus,
            boolean completed,
            OffsetDateTime executedAt,
            List<String> availableActions) {}

    private record Snapshot(
            UUID original,
            UUID spare,
            UUID location,
            UUID history,
            int oldVersion,
            int spareVersion,
            int locationVersion) {}

    private record Pair(UUID out, UUID in, Snapshot snapshot) {}

    private static BizException stale() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    static boolean linked(JdbcTemplate db, UUID id) {
        return Boolean.TRUE.equals(
                db.queryForObject(
                        "select exists(select 1 from asset.equipment_replacement where remove_id=? or install_id=?)",
                        Boolean.class,
                        id,
                        id));
    }

    private void scope(UUID original, UUID spare, UUID location) {
        access.requireRead("EQUIPMENT", original);
        access.requireRead("EQUIPMENT", spare);
        access.requireRead("ASSET_LOCATION", location);
    }

    private Snapshot capture(UUID original, UUID spare, UUID location) {
        scope(original, spare, location);
        if (original.equals(spare)) throw stale();
        var locked =
                db.queryForList(
                        "select id from asset.equipment where id in (?,?) order by id for update",
                        UUID.class,
                        original,
                        spare);
        if (locked.size() != List.of(original, spare).size()) throw stale();
        var facts =
                db.query(
                        """
            select h.id,a.version,b.version,l.version from asset.equipment a
            join asset.location l on l.id=a.location_id
            join asset.install_hist h on h.location_id=l.id and h.equipment_id=a.id and h.removed_at is null
            join asset.equipment b on b.id=? and b.location_id is null
            where a.id=? and l.id=? and l.status='ACTIVE'
            and a.use_status not in ('PENDING_SCRAP','SCRAPPED') and b.use_status not in ('PENDING_SCRAP','SCRAPPED')
            and not exists(select 1 from asset.install_hist x where x.equipment_id=b.id and x.removed_at is null)
            for update of l,h
            """,
                        (rs, i) ->
                                new Snapshot(
                                        original,
                                        spare,
                                        location,
                                        rs.getObject(1, UUID.class),
                                        rs.getInt(2),
                                        rs.getInt(3),
                                        rs.getInt(4)),
                        spare,
                        original,
                        location);
        if (facts.size() != 1) throw stale();
        return facts.getFirst();
    }

    public ReplacementView create(ReplacementInput input) {
        var snap = capture(input.originalId, input.replacementId, input.locationId);
        if (snap.oldVersion != input.originalVersion
                || snap.spareVersion != input.replacementVersion) throw stale();
        var out = new EquipmentChangeCreateRequest();
        out.setEquipmentId(snap.original);
        out.setChangeType("REMOVE");
        out.setReason(input.reason);
        var in = new EquipmentChangeCreateRequest();
        in.setEquipmentId(snap.spare);
        in.setChangeType("INSTALL");
        in.setToLocationId(snap.location);
        in.setReason(input.reason);
        var old = changes.create(out);
        var next = changes.create(in);
        db.update(
                """
            insert into asset.equipment_replacement(remove_id,install_id,original_id,replacement_id,
            location_id,history_id,original_version,replacement_version,location_version) values(?,?,?,?,?,?,?,?,?)
            """,
                old.id(),
                next.id(),
                snap.original,
                snap.spare,
                snap.location,
                snap.history,
                snap.oldVersion,
                snap.spareVersion,
                snap.locationVersion);
        return get(old.id());
    }

    private Pair pair(UUID id) {
        access.requireRead("EQUIP_CHANGE", id);
        var rows =
                db.query(
                        "select * from asset.equipment_replacement where remove_id=? or install_id=?",
                        (rs, n) ->
                                new Pair(
                                        rs.getObject("remove_id", UUID.class),
                                        rs.getObject("install_id", UUID.class),
                                        new Snapshot(
                                                rs.getObject("original_id", UUID.class),
                                                rs.getObject("replacement_id", UUID.class),
                                                rs.getObject("location_id", UUID.class),
                                                rs.getObject("history_id", UUID.class),
                                                rs.getInt("original_version"),
                                                rs.getInt("replacement_version"),
                                                rs.getInt("location_version"))),
                        id,
                        id);
        if (rows.size() != 1) throw new BizException(CommonErrors.NOT_FOUND);
        var p = rows.getFirst();
        var s = p.snapshot;
        scope(s.original, s.spare, s.location);
        return p;
    }

    private boolean allowed(EquipmentChangeRef change) {
        var user =
                (UserPrincipal)
                        SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        return actions.actions(user.userId(), change).stream()
                .anyMatch(x -> x.code().equals("execute"));
    }

    public ReplacementView get(UUID id) {
        var p = pair(id);
        var old = queries.get(p.out);
        var next = queries.get(p.in);
        if (!old.equipmentId().equals(p.snapshot.original)
                || !next.equipmentId().equals(p.snapshot.spare)
                || !"REMOVE".equals(old.changeType())
                || !"INSTALL".equals(next.changeType())
                || !p.snapshot.location.equals(old.fromLocationId())
                || !p.snapshot.location.equals(next.toLocationId())
                || old.toLocationId() != null
                || old.toOwnerOrgId() != null
                || next.fromLocationId() != null) throw stale();
        var done = "DONE".equals(old.status()) && "DONE".equals(next.status());
        return new ReplacementView(
                p.out,
                p.in,
                old.docNo(),
                next.docNo(),
                old.equipmentCode(),
                next.equipmentCode(),
                p.snapshot.location,
                old.version(),
                next.version(),
                old.status(),
                next.status(),
                done,
                done ? old.executedAt() : null,
                allowed(old) && allowed(next) ? List.of("execute") : List.of());
    }

    private EquipmentChangeActionRequest command(int version, OffsetDateTime at) {
        var r = new EquipmentChangeActionRequest();
        r.setVersion(mapper.valueToTree(version));
        r.setExecutedAt(at);
        return r;
    }

    public ReplacementView execute(UUID id, ReplacementExecution input) {
        var p = pair(id);
        var s = p.snapshot;
        for (UUID doc : List.of(p.out, p.in)) access.requireWrite("EQUIP_CHANGE", doc);
        for (UUID device : List.of(s.original, s.spare)) access.requireWrite("EQUIPMENT", device);
        db.queryForList(
                "select id from asset.equipment_change where id in (?,?) order by id for update",
                UUID.class,
                p.out,
                p.in);
        var view = get(id);
        var at = input.executedAt.truncatedTo(ChronoUnit.MICROS);
        if (view.completed
                && view.executedAt.toInstant().equals(at.toInstant())
                && view.removeVersion == input.removeVersion + 1
                && view.installVersion == input.installVersion + 1) return view;
        if (!view.availableActions.contains("execute")
                || view.removeVersion != input.removeVersion
                || view.installVersion != input.installVersion
                || !s.equals(capture(s.original, s.spare, s.location))) throw stale();
        changes.executeLeg(p.out, command(input.removeVersion, input.executedAt));
        changes.executeLeg(p.in, command(input.installVersion, input.executedAt));
        var receipt = get(id);
        if (!receipt.completed) throw stale();
        return receipt;
    }
}

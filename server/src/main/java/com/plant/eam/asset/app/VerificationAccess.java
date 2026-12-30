package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.VerificationCommandService.*;
import static com.plant.eam.asset.app.VerificationStore.*;

import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Q-691：不从核对单、主档审批或位号继承关联对象的权限。 */
@Component
@NoDataScope(reason = "资产内部快照与安装守卫，按拥有方实时范围及原单归属分别校验，任何一项不可见均按不存在处理")
class VerificationAccess {
    static final String SUBMIT = "asset:verify:submit",
            REVIEW = "asset:verify:review",
            EDIT = "asset:equipment:edit",
            CONFIRM = "asset:equipment:confirm";
    private final JdbcTemplate db;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> providers;
    private final VerificationStore store;
    private final Clock clock;

    VerificationAccess(
            JdbcTemplate db,
            PermissionApi permissions,
            UserScopeApi scopes,
            List<DocScopeApi> providers,
            VerificationStore store,
            Clock clock) {
        this.db = db;
        this.permissions = permissions;
        this.scopes = scopes;
        this.providers = providers;
        this.store = store;
        this.clock = clock;
    }

    private static Set<UUID> org(UUID owner) {
        return owner == null ? Set.of() : Set.of(owner);
    }

    boolean has(UUID actor, String permission) {
        return actor != null && permissions.has(actor, permission);
    }

    boolean covers(UUID user, String type, UUID id, boolean write, DocumentScope original) {
        var owners = providers.stream().filter(p -> p.docType().equals(type)).toList();
        if (owners.size() != 1) return false;
        var filter = scopes.scopeOf(user, type, write);
        return filter != null
                && user.equals(filter.userId())
                && type.equals(filter.docType())
                && (original == null
                        || filter.grants().stream()
                                .anyMatch(grant -> grant.includesDocument(original)))
                && owners.getFirst()
                        .scopeOf(id)
                        .filter(
                                current ->
                                        filter.grants().stream()
                                                .anyMatch(grant -> grant.includesDocument(current)))
                        .isPresent();
    }

    String readGrants(UUID user, String type, String permission) {
        if (!has(user, permission)) return "[]";
        var scope = scopes.scopeOf(user, type, false);
        if (scope == null || !user.equals(scope.userId()) || !type.equals(scope.docType()))
            throw missing();
        return scope.scopeGrantsJson();
    }

    private DocumentScope equipment(Evidence e) {
        return e == null
                ? null
                : new DocumentScope(org(e.owner()), e.specialty(), e.domain(), true, true, true);
    }

    boolean readable(UUID actor, Submission input, Evidence original) {
        var rights = permissions.authorities(actor);
        var t = input.target();
        if (t.equipmentId() != null
                && (!rights.contains("asset:equipment:view")
                        || !covers(
                                actor, "EQUIPMENT", t.equipmentId(), false, equipment(original))))
            return false;
        // 原单位置和实物当前所在位置均按原查看权限独立核实，不返回接替实物。
        if (t.equipmentId() != null) {
            var current =
                    db.queryForList(
                            "select location_id from asset.equipment where id=? and location_id is not null",
                            UUID.class,
                            t.equipmentId());
            if (!current.isEmpty()
                    && !current.getFirst().equals(t.locationId())
                    && (!rights.contains("asset:location:view")
                            || !covers(actor, "ASSET_LOCATION", current.getFirst(), false, null)))
                return false;
        }
        if (t.locationId() != null
                && (!rights.contains("asset:location:view")
                        || !covers(
                                actor,
                                "ASSET_LOCATION",
                                t.locationId(),
                                false,
                                original == null
                                        ? null
                                        : new DocumentScope(
                                                org(original.locationOwner()),
                                                null,
                                                null,
                                                true,
                                                false,
                                                false)))) return false;
        if (input.proposed() != null && input.proposed().modelId() != null) {
            if (!rights.contains("asset:class:view")) return false;
            var classes =
                    db.queryForList(
                            "select class_id from asset.model where id=?",
                            UUID.class,
                            input.proposed().modelId());
            if (classes.size() != 1
                    || !covers(actor, "ASSET_CLASS", classes.getFirst(), false, null)
                    || (original != null
                            && original.classification() != null
                            && !classes.getFirst().equals(original.classification()))) return false;
        }
        return true;
    }

    List<VerificationQueries.VerificationModelChoice> models(
            UUID actor, Evidence evidence, String query) {
        if (evidence.classification() == null
                || evidence.manufacturer() == null
                || !has(actor, "asset:class:view")
                || !covers(actor, "ASSET_CLASS", evidence.classification(), false, null))
            throw missing();
        return db.query(
                """
                select m.id,m.model_no,f.name from asset.model m
                join asset.manufacturer f on m.manufacturer_id=f.id
                join asset.equip_class c on c.id=m.class_id
                where m.class_id=? and m.manufacturer_id=? and m.enabled and c.enabled and f.enabled
                  and position(lower(?) in lower(m.model_no))>0
                order by (m.id is not distinct from ?::uuid) desc,m.model_no,m.id limit 21
                """,
                (r, n) ->
                        new VerificationQueries.VerificationModelChoice(
                                r.getObject(1, UUID.class), r.getString(2), r.getString(3)),
                evidence.classification(),
                evidence.manufacturer(),
                query,
                evidence.values().modelId());
    }

    String locationName(UUID actor, Target target) {
        if (target.locationId() == null
                || !has(actor, "asset:location:view")
                || !covers(actor, "ASSET_LOCATION", target.locationId(), false, null)) return null;
        return db.queryForObject(
                "select name from asset.location where id=?", String.class, target.locationId());
    }

    boolean writable(UUID actor, Entry row, String permission) {
        return has(actor, permission)
                && covers(
                        actor,
                        "EQUIPMENT",
                        row.target().equipmentId(),
                        true,
                        equipment(row.evidence()));
    }

    boolean verifierAuthorized(Entry row) {
        return has(row.verifier(), SUBMIT) && readable(row.verifier(), row.input(), row.evidence());
    }

    boolean approverAuthorized(Entry row) {
        var approver = row.approver();
        return approver != null
                && !approver.equals(row.verifier())
                && !approver.equals(row.applicant())
                && readable(approver, row.input(), row.evidence())
                && writable(approver, row, CONFIRM);
    }

    // 只对核对来源追加原件关联校验。普通单笔和导入仍由各自的原校验负责。
    boolean masterAllowed(
            UUID review, UUID user, UUID applicant, EquipmentMasterReviews.Line line) {
        if (!line.origin().startsWith("VERIFY/")) return true;
        var linked = store.linked(review);
        if (linked.isEmpty()) return false;
        var row = linked.get();
        return row.origin().equals(line.origin())
                && "REFERRED".equals(row.status())
                && applicant.equals(row.reviewedBy())
                && !user.equals(row.verifier())
                && row.target().equipmentId().equals(line.equipment())
                && row.target().equipmentVersion().equals(line.version())
                && readable(user, row.input(), row.evidence())
                && has(applicant, REVIEW)
                && readable(applicant, row.input(), row.evidence())
                && verifierAuthorized(row)
                && current(row);
    }

    private record Device(
            UUID owner,
            String specialty,
            String domain,
            UUID classification,
            UUID manufacturer,
            UUID location,
            String tag,
            Integer version,
            Proposal values) {}

    private record Place(UUID owner, String tag, int version, String status) {}

    private record Installation(
            UUID id, UUID equipment, UUID location, Instant since, boolean open) {}

    private void lock(Target t) {
        // 和安装、导入保持位置在前，实物在后。等锁后重新读取全部依据。
        if (t.locationId() != null
                && db.queryForList(
                                        "select id from asset.location where id=? for share",
                                        UUID.class,
                                        t.locationId())
                                .size()
                        != 1) throw missing();
        if (t.equipmentId() != null
                && db.queryForList(
                                        "select id from asset.equipment where id=? for update",
                                        UUID.class,
                                        t.equipmentId())
                                .size()
                        != 1) throw missing();
    }

    Evidence capture(Submission input, boolean locking) {
        var t = input.target();
        if (locking) lock(t);
        var device =
                t.equipmentId() == null
                        ? null
                        : db
                                .query(
                                        """
             select owner_org_id,specialty_code,domain_code,class_id,manufacturer_id,location_id,tag_no,version,
                    name,model_id,serial_no,use_status,tech_status
             from asset.equipment where id=?
            """,
                                        (r, n) ->
                                                new Device(
                                                        r.getObject(1, UUID.class),
                                                        r.getString(2),
                                                        r.getString(3),
                                                        r.getObject(4, UUID.class),
                                                        r.getObject(5, UUID.class),
                                                        r.getObject(6, UUID.class),
                                                        r.getString(7),
                                                        r.getInt(8),
                                                        new Proposal(
                                                                r.getString(9),
                                                                r.getObject(10, UUID.class),
                                                                r.getString(11),
                                                                r.getString(12),
                                                                r.getString(13))),
                                        t.equipmentId())
                                .stream()
                                .findFirst()
                                .orElseThrow(VerificationCommandService::missing);
        var place =
                t.locationId() == null
                        ? null
                        : db
                                .query(
                                        """
            select effective_owner_org_id,tag_no,version,status from asset.location where id=?
            """,
                                        (r, n) ->
                                                new Place(
                                                        r.getObject(1, UUID.class),
                                                        r.getString(2),
                                                        r.getInt(3),
                                                        r.getString(4)),
                                        t.locationId())
                                .stream()
                                .findFirst()
                                .orElseThrow(VerificationCommandService::missing);
        if (place != null
                && (!"ACTIVE".equals(place.status()) || place.version() != t.locationVersion()))
            throw conflict();
        if (device != null
                && (!device.version().equals(t.equipmentVersion())
                        || !Objects.equals(device.location(), t.locationId())
                        || (place != null
                                && (!Objects.equals(place.owner(), device.owner())
                                        || !Objects.equals(place.tag(), device.tag())))))
            throw conflict();
        // Q-582 半开时段。与扫码保持一致，不能只数未填拆下时间的记录。
        var now = OffsetDateTime.now(clock);
        var rows =
                db.query(
                        locking
                                ? """
           select id,equipment_id,location_id,installed_at,removed_at is null from asset.install_hist
           where (equipment_id=? or location_id=?) and (removed_at is null or (installed_at<=? and removed_at>?)) for share
           """
                                : """
           select id,equipment_id,location_id,installed_at,removed_at is null from asset.install_hist
           where (equipment_id=? or location_id=?) and (removed_at is null or (installed_at<=? and removed_at>?))
           """,
                        (r, n) ->
                                new Installation(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getObject(3, UUID.class),
                                        r.getObject(4, OffsetDateTime.class).toInstant(),
                                        r.getBoolean(5)),
                        t.equipmentId(),
                        t.locationId(),
                        now,
                        now);
        if (rows.size() > 1) throw conflict();
        var installed = rows.isEmpty() ? null : rows.getFirst();
        if (installed != null && (!installed.open() || installed.since().isAfter(now.toInstant())))
            throw conflict();
        if (device != null
                && (installed == null
                        ? t.installationId() != null
                        : !installed.id().equals(t.installationId())
                                || !installed.equipment().equals(t.equipmentId())
                                || !installed.location().equals(t.locationId())
                                || installed.since().isAfter(input.verifiedAt()))) throw conflict();
        if (input.proposed() != null && input.proposed().modelId() != null) {
            var selections =
                    db.queryForList(
                            """
             select m.id from asset.model m join asset.manufacturer f on f.id=m.manufacturer_id
             where m.id=? and m.enabled and f.enabled and (?::uuid is null or (m.class_id=? and m.manufacturer_id=?))
             """,
                            UUID.class,
                            input.proposed().modelId(),
                            t.equipmentId(),
                            device == null ? null : device.classification(),
                            device == null ? null : device.manufacturer());
            if (selections.size() != 1) throw missing();
        }
        // EXTRA 只在内部比对占用是否变化，绝不向核对人返回其他实物资料。
        return new Evidence(
                device == null ? null : device.values(),
                device == null ? null : device.owner(),
                device == null ? null : device.specialty(),
                device == null ? null : device.domain(),
                device == null ? null : device.classification(),
                device == null ? null : device.manufacturer(),
                place == null ? null : place.owner(),
                place == null ? null : place.tag(),
                installed == null ? null : installed.since(),
                installed == null ? null : installed.id());
    }

    boolean current(Entry row) {
        try {
            return row.evidence().equals(capture(row.input(), false));
        } catch (BizException failure) {
            if (failure.status() == CommonErrors.VERSION_CONFLICT.status()
                    || failure.status() == CommonErrors.NOT_FOUND.status()) return false;
            throw failure;
        }
    }
}

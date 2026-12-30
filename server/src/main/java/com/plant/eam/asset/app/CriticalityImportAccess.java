package com.plant.eam.asset.app;

import com.plant.eam.asset.api.LocationApi;
import com.plant.eam.asset.app.CriticalityImportDef.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.org.api.OrgVisibleEmployeeApi;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** Q-593、Q-687：设备写范围独立于普通资料编辑权限，位号只作原安装核对。 */
@Component
@NoDataScope(reason = "本人 T07 原来源，位置经 LocationApi，人员经 org::api，设备核对象 READ 与同一授权的属地、专业、域 WRITE")
final class CriticalityImportAccess {
    private final JdbcTemplate jdbc;
    private final LocationApi locations;
    private final OrgVisibleEmployeeApi employees;
    private final PermissionApi permissions;
    private final DataScopeChecker access;
    private final UserScopeApi scopes;
    private final Clock clock;

    CriticalityImportAccess(
            JdbcTemplate jdbc,
            LocationApi locations,
            OrgVisibleEmployeeApi employees,
            PermissionApi permissions,
            DataScopeChecker access,
            UserScopeApi scopes,
            Clock clock) {
        this.jdbc = jdbc;
        this.locations = locations;
        this.employees = employees;
        this.permissions = permissions;
        this.access = access;
        this.scopes = scopes;
        this.clock = clock;
    }

    void require(UUID actor) {
        require(actor, CriticalityImportDef.PERMISSIONS);
    }

    private void require(UUID actor, List<String> required) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (actor == null
                || auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || !actor.equals(p.userId())) throw denied();
        for (var permission : required) if (!permissions.has(actor, permission)) throw denied();
        if (auth != SecurityContextHolder.getContext().getAuthentication()) throw denied();
    }

    Optional<UUID> person(UUID actor, String employee, boolean lock) {
        return employees.uniqueVisible(employee, scopes.scopeOf(actor, "ORG_PERSON", false), lock);
    }

    private record Original(
            UUID receipt,
            UUID equipment,
            String code,
            UUID location,
            UUID installation,
            int version) {}

    private Original original(UUID actor, Input input) {
        var records =
                jdbc.query(
                        """
            select id,equipment_id,equip_code,location_id,installation_id,written_version
            from asset.equipment_import_receipt
            where created_by=? and batch_code=? and tag_no=? and action='CREATED'
            """,
                        (r, n) ->
                                new Original(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getString(3),
                                        r.getObject(4, UUID.class),
                                        r.getObject(5, UUID.class),
                                        r.getInt(6)),
                        actor,
                        input.batch(),
                        input.tag());
        if (records.size() != 1) throw new Invalid("tagNo", "请核对本人同批的 T07 原创建回执");
        return records.getFirst();
    }

    record Device(
            UUID id,
            String code,
            UUID owner,
            String specialty,
            String domain,
            UUID location,
            String tag,
            UUID classification,
            int classVersion,
            String forced,
            int version,
            String level,
            OffsetDateTime assessedAt) {
        Device written(String newLevel, OffsetDateTime at) {
            return new Device(
                    id,
                    code,
                    owner,
                    specialty,
                    domain,
                    location,
                    tag,
                    classification,
                    classVersion,
                    forced,
                    Math.addExact(version, 1),
                    newLevel,
                    at);
        }
    }

    record Installation(UUID id, UUID equipment, UUID location, OffsetDateTime since) {}

    record Target(
            Device device,
            int positionVersion,
            Installation installation,
            UUID assessor,
            UUID origin,
            int expected) {
        Target written(String level, OffsetDateTime at) {
            return new Target(
                    device.written(level, at),
                    positionVersion,
                    installation,
                    assessor,
                    origin,
                    expected);
        }
    }

    Target resolve(UUID actor, Input input, boolean lock) {
        require(actor);
        UUID assessor =
                person(actor, input.employee(), lock)
                        .orElseThrow(() -> new Invalid("assessorEmpNo", "无法核实评估人工号，请核对工号和人员查看范围"));
        return resolveTarget(actor, input, lock, assessor, CriticalityImportDef.PERMISSIONS);
    }

    Target bom(UUID actor, String batch, String code, Integer version, String tag, boolean lock) {
        require(actor, BomImportDef.EQUIPMENT);
        return resolveTarget(
                actor,
                new Input(batch, code, version, tag, null, null, null),
                lock,
                null,
                BomImportDef.EQUIPMENT);
    }

    private Target resolveTarget(
            UUID actor, Input input, boolean lock, UUID assessor, List<String> required) {
        var origin = input.batch() == null ? null : original(actor, input);
        String code = origin == null ? input.code() : origin.code();
        var position =
                locations
                        .byTag(input.tag())
                        .orElseThrow(() -> new Invalid("tagNo", "位号不存在、停用或不可见"));
        if (!Set.of("TAG", "SUB_TAG").contains(position.nodeType())
                || position.effectiveOwnerOrgId() == null) throw new Invalid("tagNo", "请核对启用位号及属地");
        var device = device(actor, code);
        if (!input.tag().equals(device.tag())
                || !position.id().equals(device.location())
                || !position.effectiveOwnerOrgId().equals(device.owner()))
            throw new Invalid("tagNo", "编码与现装实物或属地不符，请核对安装履历");
        if (lock) {
            if (jdbc.queryForList(
                                            "select id from asset.location where id=? and version=? for share",
                                            UUID.class,
                                            position.id(),
                                            position.version())
                                    .size()
                            != 1
                    || jdbc.queryForList(
                                            "select id from asset.equipment where id=? and version=? for update",
                                            UUID.class,
                                            device.id(),
                                            device.version())
                                    .size()
                            != 1
                    || jdbc.queryForList(
                                            "select id from asset.equip_class where id=? and version=? for share",
                                            UUID.class,
                                            device.classification(),
                                            device.classVersion())
                                    .size()
                            != 1
                    || !position.equals(locations.byTag(input.tag()).orElse(null))
                    || !device.equals(device(actor, code)))
                throw new Invalid("equipmentVersion", "设备、位号或子类已变，请重新预校验");
            access.requireWrite("EQUIPMENT", device.id());
        }
        var installation = installation(device, lock);
        if (origin != null
                && (!origin.equipment().equals(device.id())
                        || !origin.location().equals(position.id())
                        || !origin.installation().equals(installation.id())))
            throw new Invalid("tagNo", "T07 原安装已变化，不能用旧表更新现装设备");
        require(actor, required);
        return new Target(
                device,
                position.version(),
                installation,
                assessor,
                origin == null ? null : origin.receipt(),
                origin == null ? input.expected() : origin.version());
    }

    private Device device(UUID actor, String code) {
        var ids =
                jdbc.queryForList(
                        "select id from asset.equipment where equip_code=?", UUID.class, code);
        if (ids.size() != 1 || !access.canRead("EQUIPMENT", ids.getFirst())) throw inaccessible();
        var rows =
                jdbc.query(
                        """
            select e.id,e.equip_code,e.owner_org_id,e.specialty_code,e.domain_code,e.location_id,e.tag_no,
                   c.id,c.version,c.force_criticality,e.version,e.criticality,e.criticality_at
            from asset.equipment e join asset.equip_class c on c.id=e.class_id and c.level=3 and c.enabled
            where e.id=? and e.equip_code=?
            """,
                        (r, n) ->
                                new Device(
                                        r.getObject(1, UUID.class),
                                        r.getString(2),
                                        r.getObject(3, UUID.class),
                                        r.getString(4),
                                        r.getString(5),
                                        r.getObject(6, UUID.class),
                                        r.getString(7),
                                        r.getObject(8, UUID.class),
                                        r.getInt(9),
                                        r.getString(10),
                                        r.getInt(11),
                                        r.getString(12),
                                        r.getObject(13, OffsetDateTime.class)),
                        ids.getFirst(),
                        code);
        if (rows.size() != 1 || !writable(actor, rows.getFirst())) throw inaccessible();
        return rows.getFirst();
    }

    private boolean writable(UUID actor, Device d) {
        var scope = scopes.scopeOf(actor, "EQUIPMENT", true);
        if (scope == null || !actor.equals(scope.userId()) || !"EQUIPMENT".equals(scope.docType()))
            throw denied();
        return d.owner() != null
                && scope.includesDocument(
                        d.id(),
                        new DocumentScope(
                                Set.of(d.owner()), d.specialty(), d.domain(), true, true, true),
                        true);
    }

    private Installation installation(Device device, boolean lock) {
        var rows =
                jdbc.query(
                        lock
                                ? """
            select id,equipment_id,location_id,installed_at from asset.install_hist
            where (equipment_id=? or location_id=?) and removed_at is null for share
            """
                                : """
            select id,equipment_id,location_id,installed_at from asset.install_hist
            where (equipment_id=? or location_id=?) and removed_at is null
            """,
                        (r, n) ->
                                new Installation(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getObject(3, UUID.class),
                                        r.getObject(4, OffsetDateTime.class)),
                        device.id(),
                        device.location());
        if (rows.size() != 1
                || !device.id().equals(rows.getFirst().equipment())
                || !device.location().equals(rows.getFirst().location())
                || rows.getFirst().since().toInstant().isAfter(clock.instant()))
            throw new Invalid("tagNo", "原设备已拆下、换装或当前安装不唯一，请核对安装履历");
        return rows.getFirst();
    }

    boolean readable(UUID actor, UUID job, String source) {
        require(actor);
        if (source == null || job == null) return false;
        record Reference(UUID equipment, UUID location, UUID assessor) {}
        var refs =
                jdbc.query(
                        """
            select r.equipment_id,r.location_id,a.assessor_id
            from asset.criticality_import_receipt r join asset.criticality_assessment a on a.id=r.assessment_id
            where r.created_by=? and (r.job_id=? or r.source_sha256=? or exists (
                select 1 from asset.criticality_import_result_ref f
                where f.job_id=? and f.created_by=r.created_by and f.receipt_id=r.id))
            """,
                        (r, n) ->
                                new Reference(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getObject(3, UUID.class)),
                        actor,
                        job,
                        source,
                        job);
        for (var ref : refs) {
            if (!access.canRead("EQUIPMENT", ref.equipment())
                    || !access.canRead("ASSET_LOCATION", ref.location())
                    || !access.canRead("ORG_PERSON", ref.assessor())) return false;
        }
        require(actor);
        return true;
    }

    private static Invalid inaccessible() {
        return new Invalid("equipCode", "设备或子类不可用，请核对编码与可操作范围");
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}

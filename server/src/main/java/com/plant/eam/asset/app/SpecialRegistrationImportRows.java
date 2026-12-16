package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.SpecialRegistrationImportDef.cell;

import com.plant.eam.asset.api.LocationApi;
import com.plant.eam.asset.api.LocationRef;
import com.plant.eam.asset.api.SpecialRegistrationRef;
import com.plant.eam.asset.app.SpecialRegistrationImportDef.Invalid;
import com.plant.eam.asset.app.SpecialRegistrationImportDef.Sheet;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import com.plant.eam.common.security.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

/** Q-593：原始回执、实物、有效安装和专属登记必须同时匹配。 */
@Component
@NoDataScope(reason = "仅查当前创建人自己的来源回执；范围外目标不暴露，位置与设备分别复核 READ、设备 WRITE，同事务复用既有登记保存")
final class SpecialRegistrationImportRows {
    private final JdbcTemplate jdbc;
    private final LocationApi locations;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final DataScopeChecker access;
    private final EquipmentStatusWriteGuard guard;
    private final SpecialRegistrationSaveService registrations;
    private final SpecialRegistrationImportValues values;
    private final Clock clock;
    private final ObjectMapper mapper;

    SpecialRegistrationImportRows(
            JdbcTemplate jdbc,
            LocationApi locations,
            PermissionApi permissions,
            UserScopeApi scopes,
            DataScopeChecker access,
            EquipmentStatusWriteGuard guard,
            SpecialRegistrationSaveService registrations,
            SpecialRegistrationImportValues values,
            Clock clock,
            ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.locations = locations;
        this.permissions = permissions;
        this.scopes = scopes;
        this.access = access;
        this.guard = guard;
        this.registrations = registrations;
        this.values = values;
        this.clock = clock;
        this.mapper = mapper;
    }

    private record Equipment(
            UUID id,
            String code,
            String tag,
            UUID location,
            UUID owner,
            String specialty,
            String domain,
            boolean special,
            String kind,
            String catalog,
            int version) {}

    private record Installation(UUID id, UUID equipment, UUID location, OffsetDateTime since) {}

    private record Initial(
            UUID receipt,
            UUID equipment,
            String code,
            UUID location,
            UUID installation,
            int equipmentVersion) {}

    private record Receipt(
            UUID initialReceipt,
            UUID equipment,
            UUID location,
            UUID installation,
            UUID registration,
            int equipmentVersion,
            int registrationVersion) {}

    record Plan(
            String action,
            String binding,
            String rowHash,
            UUID initialReceipt,
            Equipment equipment,
            LocationRef location,
            Installation installation,
            SpecialRegistrationRef current,
            SpecialRegistrationSaveService.Command command) {}

    Plan plan(ImportRow row, ImportContext context, Sheet sheet) {
        UUID actor = context.operatorId();
        requireActor(actor);
        if (!row.values().containsKey(sheet.marker())) throw new Invalid(null, "登记模板已变，请重新下载并核对");
        SpecialRegistrationImportValues.rejectFiles(row, context, sheet);
        String tag = cell(row, "tagNo");
        if (tag == null || !tag.matches("[A-Z0-9-]{1,50}"))
            throw new Invalid("tagNo", "填写规范位号，仅大写字母、数字、短横线");
        String operation = cell(row, "operation");
        if (!"CREATE".equals(operation) && (!"UPDATE".equals(operation) || sheet.initial()))
            throw new Invalid(
                    "operation", sheet.initial() ? "首次建库只能明确新增登记（CREATE）" : "请选择 CREATE 或 UPDATE");
        boolean create = "CREATE".equals(operation);
        String code = cell(row, "equipCode");
        Integer expected = SpecialRegistrationImportValues.number(row, "equipmentVersion");
        Integer expectedRegistration =
                SpecialRegistrationImportValues.number(row, "registrationVersion");
        if (create ? expectedRegistration != null : expectedRegistration == null)
            throw new Invalid(
                    "registrationVersion", create ? "新增登记须留空登记版本，确认原本无登记" : "修改须填写当前登记版本");
        if (sheet.initial()) {
            if (code != null || expected != null)
                throw new Invalid("equipCode", "首次建库使用原 T07 回执；已有永久编码请用维护模板");
        } else if (code == null || !code.matches("EQ[0-9]{7}") || expected == null) {
            throw new Invalid(
                    code == null || !code.matches("EQ[0-9]{7}") ? "equipCode" : "equipmentVersion",
                    "维护须填写永久设备编码及设备版本，不能用位号代替设备");
        }
        var location = location(tag, context.confirming());
        Initial mapped = sheet.initial() ? initial(actor, sheet.batch(), tag) : null;
        var device = equipment(mapped == null ? code : mapped.code(), actor);
        if (!tag.equals(device.tag())
                || !location.id().equals(device.location())
                || !location.effectiveOwnerOrgId().equals(device.owner()))
            throw new Invalid("tagNo", "原设备与当前位号或属地不一致，请核对安装履历");
        if (!device.special() || !sheet.kind().equals(device.kind()))
            throw new Invalid("equipCode", "设备不是此模板种类的当前特种设备");
        String catalog = cell(row, "seCatalogCode");
        if (catalog != null && !catalog.equals(device.catalog()))
            throw new Invalid("seCatalogCode", "所填品种不是该实物的当前特种设备目录项");
        if (context.confirming()
                && !actor.equals(guard.lockForEdit(device.id(), device.version()).actorId()))
            throw denied();
        var installation = installation(device.id(), location.id(), context.confirming());
        UUID origin = mapped == null ? null : mapped.receipt();
        if (mapped != null
                && (!device.id().equals(mapped.equipment())
                        || !location.id().equals(mapped.location())
                        || !installation.id().equals(mapped.installation())))
            throw new Invalid("tagNo", "同批 T07 回执对应的原安装已变，请核对而不要按现装设备登记");
        var previous = registration(device.id(), context.confirming());
        String hash = hash(row, sheet);
        Receipt receipt = receipt(actor, hash);
        var binding =
                ImportFingerprint.of(
                        hash,
                        Objects.toString(origin, null),
                        device.id().toString(),
                        device.code(),
                        Integer.toString(device.version()),
                        location.id().toString(),
                        location.tagNo(),
                        Integer.toString(location.version()),
                        location.effectiveOwnerOrgId().toString(),
                        installation.id().toString(),
                        installation.since().toString(),
                        previous == null ? null : previous.id().toString(),
                        previous == null ? null : Integer.toString(previous.version()),
                        previous == null ? null : mapper.writeValueAsString(previous),
                        sheet.template() == null ? null : sheet.template().definition().toString(),
                        device.kind(),
                        device.catalog());
        if (!device.equals(equipment(device.code(), actor))
                || !location.equals(location(tag, false))
                || !installation.equals(installation(device.id(), location.id(), false))
                || !Objects.equals(previous, registration(device.id(), false)))
            throw new Invalid("tagNo", "核对期间设备、安装或登记已变化，请重新预校验");
        requireActor(actor);
        if (receipt != null) {
            if (!Objects.equals(origin, receipt.initialReceipt())
                    || !device.id().equals(receipt.equipment())
                    || !location.id().equals(receipt.location())
                    || !installation.id().equals(receipt.installation())
                    || device.version() != receipt.equipmentVersion()
                    || previous == null
                    || !previous.id().equals(receipt.registration())
                    || previous.version() != receipt.registrationVersion())
                throw new Invalid("registrationVersion", "原登记回执对应的设备、安装或登记版本已变化，请重新核对");
            return new Plan(
                    "REPLAYED",
                    binding,
                    hash,
                    origin,
                    device,
                    location,
                    installation,
                    previous,
                    null);
        }
        if (device.version() != (mapped == null ? expected : mapped.equipmentVersion()))
            throw new Invalid("equipmentVersion", "设备版本已变化，请核对现装设备与原始回执");
        if (create) {
            if (previous != null)
                throw new Invalid("registrationVersion", "该设备已有登记，不能以新增覆盖，请核对后按当前登记版本修改");
        } else if (previous == null || previous.version() != expectedRegistration) {
            throw new Invalid("registrationVersion", "登记不存在或登记版本已变化，请重新核对");
        }
        var command = values.command(row, sheet, previous, device.version());
        return new Plan(
                create ? "CREATED" : "UPDATED",
                binding,
                hash,
                origin,
                device,
                location,
                installation,
                previous,
                command);
    }

    UpsertResult write(ImportRow row, ImportContext context, Plan plan) {
        if (!context.confirming()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
        requireActor(context.operatorId());
        var device = plan.equipment();
        if (plan.command() == null) return result(plan, plan.current(), device.version());
        SpecialRegistrationRef written = registrations.save(device.id(), plan.command());
        int equipmentVersion = Math.addExact(device.version(), 1);
        int registrationVersion =
                plan.current() == null ? 0 : Math.addExact(plan.current().version(), 1);
        if (written == null
                || written.id() == null
                || !device.id().equals(written.equipmentId())
                || written.version() != registrationVersion
                || (plan.current() != null && !written.id().equals(plan.current().id()))
                || equipment(device.code(), context.operatorId()).version() != equipmentVersion
                || !written.equals(registration(device.id(), true))
                || !plan.installation()
                        .equals(installation(device.id(), plan.location().id(), true)))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        requireActor(context.operatorId());
        if (jdbc.update(
                        """
                insert into asset.special_registration_import_receipt(
                    created_at,created_by,job_id,source_sha256,sheet_index,sheet_name,row_no,row_sha256,
                    t07_receipt_id,equipment_id,location_id,installation_id,registration_id,
                    equipment_version,registration_version,action)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,
                        OffsetDateTime.now(clock),
                        context.operatorId(),
                        context.jobId(),
                        context.sourceHash(),
                        row.sheetIndex(),
                        row.sheetName(),
                        row.rowNumber(),
                        plan.rowHash(),
                        plan.initialReceipt(),
                        device.id(),
                        plan.location().id(),
                        plan.installation().id(),
                        written.id(),
                        equipmentVersion,
                        registrationVersion,
                        plan.action())
                != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        return result(plan, written, equipmentVersion);
    }

    private UpsertResult result(
            Plan plan, SpecialRegistrationRef registration, int equipmentVersion) {
        return new UpsertResult(
                registration.id(),
                "CREATED".equals(plan.action()),
                Map.of(
                        "equipCode",
                        plan.equipment().code(),
                        "tagNo",
                        plan.location().tagNo(),
                        "equipmentVersion",
                        equipmentVersion,
                        "registrationVersion",
                        registration.version(),
                        "registrationId",
                        registration.id().toString(),
                        "action",
                        plan.action()),
                "REPLAYED".equals(plan.action()));
    }

    private Initial initial(UUID actor, String batch, String tag) {
        var rows =
                jdbc.query(
                        """
                select id,equipment_id,equip_code,location_id,installation_id,written_version
                from asset.equipment_import_receipt
                where created_by=? and batch_code=? and tag_no=? and action='CREATED'
                """,
                        (r, n) ->
                                new Initial(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getString(3),
                                        r.getObject(4, UUID.class),
                                        r.getObject(5, UUID.class),
                                        r.getInt(6)),
                        actor,
                        batch,
                        tag);
        if (rows.size() != 1) throw new Invalid("tagNo", "未找到本人本批次的 T07 成功创建回执；请核对原建库批次");
        return rows.getFirst();
    }

    private Receipt receipt(UUID actor, String hash) {
        var rows =
                jdbc.query(
                        """
                select t07_receipt_id,equipment_id,location_id,installation_id,registration_id,
                       equipment_version,registration_version
                from asset.special_registration_import_receipt where created_by=? and row_sha256=?
                """,
                        (r, n) ->
                                new Receipt(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getObject(3, UUID.class),
                                        r.getObject(4, UUID.class),
                                        r.getObject(5, UUID.class),
                                        r.getInt(6),
                                        r.getInt(7)),
                        actor,
                        hash);
        if (rows.size() > 1) throw new Invalid("registrationVersion", "来源回执不唯一，不能修改登记");
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private LocationRef location(String tag, boolean lock) {
        var found = locations.byTag(tag).orElseThrow(() -> new Invalid("tagNo", "位号不存在、停用或不可见"));
        if (!Set.of("TAG", "SUB_TAG").contains(found.nodeType())
                || found.effectiveOwnerOrgId() == null)
            throw new Invalid("tagNo", "请选择具有明确属地的启用位号");
        if (lock
                && (jdbc.queryForList(
                                                "select id from asset.location where id=? for update",
                                                UUID.class,
                                                found.id())
                                        .size()
                                != 1
                        || !locations.byTag(tag).equals(Optional.of(found))))
            throw new Invalid("tagNo", "位号已变化，请重新核对");
        return found;
    }

    private Equipment equipment(String code, UUID actor) {
        var ids =
                jdbc.queryForList(
                        "select id from asset.equipment where equip_code=?", UUID.class, code);
        if (ids.size() != 1 || !access.canRead("EQUIPMENT", ids.getFirst())) throw inaccessible();
        var selected =
                jdbc.query(
                        """
                select id,equip_code,tag_no,location_id,owner_org_id,specialty_code,domain_code,
                       special_equipment,se_kind_code,se_catalog_code,version
                from asset.equipment where id=?
                """,
                        (r, n) ->
                                new Equipment(
                                        r.getObject(1, UUID.class),
                                        r.getString(2),
                                        r.getString(3),
                                        r.getObject(4, UUID.class),
                                        r.getObject(5, UUID.class),
                                        r.getString(6),
                                        r.getString(7),
                                        r.getBoolean(8),
                                        r.getString(9),
                                        r.getString(10),
                                        r.getInt(11)),
                        ids.getFirst());
        if (selected.size() != 1 || !code.equals(selected.getFirst().code())) throw inaccessible();
        var device = selected.getFirst();
        var scope = scopes.scopeOf(actor, "EQUIPMENT", true);
        if (scope == null || !actor.equals(scope.userId()) || !"EQUIPMENT".equals(scope.docType()))
            throw denied();
        if (device.owner() == null
                || !scope.includesDocument(
                        device.id(),
                        new DocumentScope(
                                Set.of(device.owner()),
                                device.specialty(),
                                device.domain(),
                                true,
                                true,
                                true),
                        true)) throw inaccessible();
        requireActor(actor);
        return device;
    }

    private Installation installation(UUID equipment, UUID location, boolean lock) {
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
                        equipment,
                        location);
        if (rows.size() != 1
                || !equipment.equals(rows.getFirst().equipment())
                || !location.equals(rows.getFirst().location())
                || rows.getFirst().since().toInstant().isAfter(clock.instant()))
            throw new Invalid("tagNo", "原设备已拆下、换装或安装关系不唯一");
        return rows.getFirst();
    }

    private SpecialRegistrationRef registration(UUID id, boolean lock) {
        var rows =
                jdbc.query(
                        lock
                                ? "select * from asset.special_equipment_reg where equipment_id=? for update"
                                : "select * from asset.special_equipment_reg where equipment_id=?",
                        (r, n) ->
                                new SpecialRegistrationRef(
                                        r.getObject("id", UUID.class),
                                        id,
                                        r.getString("reg_cert_no"),
                                        r.getString("register_code"),
                                        r.getString("device_code"),
                                        r.getString("internal_no"),
                                        r.getString("inspection_org"),
                                        r.getObject("last_inspection_date", LocalDate.class),
                                        r.getString("inspection_conclusion"),
                                        r.getObject("inspection_cycle_months", Integer.class),
                                        r.getObject("next_inspection_date", LocalDate.class),
                                        r.getBoolean("next_date_manual"),
                                        r.getString("safety_grade"),
                                        r.getString("attrs") == null
                                                ? null
                                                : mapper.readTree(r.getString("attrs")),
                                        r.getObject("attr_version_id", UUID.class),
                                        r.getInt("version")),
                        id);
        if (rows.size() > 1) throw new Invalid("registrationVersion", "设备登记不唯一，请人工核对");
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private String hash(ImportRow row, Sheet sheet) {
        var parts = new ArrayList<String>();
        parts.add(sheet.marker());
        new TreeMap<>(row.values())
                .forEach(
                        (key, value) -> {
                            if (value != null && !value.toString().isBlank()) {
                                parts.add(key);
                                parts.add(value.toString());
                            }
                        });
        return ImportFingerprint.of(parts.toArray(String[]::new));
    }

    private void requireActor(UUID expected) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (expected == null
                || auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || !expected.equals(p.userId())) throw denied();
        for (String permission : SpecialRegistrationImportDef.PERMISSIONS)
            if (!permissions.has(expected, permission)) throw denied();
        if (auth != SecurityContextHolder.getContext().getAuthentication()) throw denied();
    }

    private static Invalid inaccessible() {
        return new Invalid("equipCode", "设备不存在或不在当前可操作范围");
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}

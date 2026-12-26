package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.EquipmentImportDef.value;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.EquipmentImportDef.Invalid;
import com.plant.eam.asset.app.EquipmentImportDef.Sheet;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import com.plant.eam.common.security.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Q-593：所有安装比对都使用原安装 ID，不能只比位号、设备状态甚至设备版本。 */
@Component
@NoDataScope(reason = "只读本人的来源映射；位置经 LocationApi，设备按 READ + WRITE 和原实物编号复核；首次按拟归属及分类验证，实际写入走原设备服务")
final class EquipmentImportResolver {
    private final JdbcTemplate jdbc;
    private final LocationApi locations;
    private final EquipmentApi equipments;
    private final UserScopeApi scopes;
    private final DataScopeChecker access;
    private final EquipmentStatusWriteGuard guard;
    private final EquipmentImportInputs inputs;
    private final Clock clock;

    EquipmentImportResolver(
            JdbcTemplate jdbc,
            LocationApi locations,
            EquipmentApi equipments,
            UserScopeApi scopes,
            DataScopeChecker access,
            EquipmentStatusWriteGuard guard,
            EquipmentImportInputs inputs,
            Clock clock) {
        this.jdbc = jdbc;
        this.locations = locations;
        this.equipments = equipments;
        this.scopes = scopes;
        this.access = access;
        this.guard = guard;
        this.inputs = inputs;
        this.clock = clock;
    }

    record Plan(
            String action,
            String binding,
            String rowHash,
            LocationRef location,
            EquipmentRef equipment,
            UUID installation,
            EquipmentCreateRequest create,
            EquipmentUpdateRequest update) {}

    private record Receipt(
            UUID equipment, String code, int version, UUID location, UUID installation) {}

    private record Model(UUID maker, UUID model, int makerVersion, int modelVersion) {}

    Plan plan(ImportRow row, ImportContext context, Sheet sheet) {
        if (!row.values().containsKey(sheet.marker())) throw new Invalid(null, "模板版本已变化，请重新下载并核对");
        var tag = value(row, "tagNo");
        if (tag == null || !tag.matches("[A-Z0-9-]{1,50}"))
            throw new Invalid("tagNo", "位号只能包含大写字母、数字和短横线，不能含空格");
        String code = value(row, "equipCode"), version = value(row, "version");
        if (sheet.initial() && (code != null || version != null))
            throw new Invalid("equipCode", "已有设备编码或版本，请改用按编码维护模板");
        if (!sheet.initial() && (code == null || !code.matches("EQ[0-9]{7}")))
            throw new Invalid("equipCode", "必须填写永久设备编码，位号不能代替实物");
        int expected = sheet.initial() ? -1 : version(version);
        var location = location(tag, context.confirming());
        var classification = sheet.classification();
        requireWrite(
                context.operatorId(),
                null,
                location.effectiveOwnerOrgId(),
                classification.specialtyCode(),
                classification.domainCode());
        String rowHash = rowHash(row, sheet);
        Receipt prior = receipt(context.operatorId(), rowHash);
        EquipmentRef equipment = null;
        UUID installation = null;
        if (prior != null || !sheet.initial()) {
            equipment = equipment(prior == null ? code : prior.code(), context);
            if (!equipment.classId().equals(classification.id())
                    || !location.id().equals(equipment.locationId())
                    || !tag.equals(equipment.tagNo())
                    || !location.effectiveOwnerOrgId().equals(equipment.ownerOrgId()))
                throw new Invalid(
                        "tagNo",
                        prior == null
                                ? "设备与子类、当前位号或属地不一致，调拨或换装请走设备变动申请"
                                : "历史回执的设备已发生变动，不能用原表覆盖当前设备");
            installation = installation(equipment.id(), location.id(), context.confirming());
            if (prior != null) {
                if (!prior.equipment().equals(equipment.id())
                        || prior.version() != equipment.version()
                        || !prior.location().equals(location.id())
                        || !prior.installation().equals(installation))
                    throw new Invalid("version", "历史回执对应的安装或版本已变化，请核对现状后重新填表");
            } else {
                if (expected != equipment.version())
                    throw new Invalid("version", "设备版本已过期，当前版本为 " + equipment.version() + "，请重新核对");
                if (Set.of("PENDING_SCRAP", "SCRAPPED").contains(equipment.useStatus()))
                    throw new Invalid("equipCode", "待报废或已报废设备不允许普通导入维护");
            }
        } else {
            // 首建必须是未建档位置；不能借旧位号、空缺期、换批或换名重新建档。
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
                    select exists(select 1 from asset.install_hist where location_id=?)
                        or exists(select 1 from asset.equipment where location_id=?)
                        or exists(select 1 from asset.location where tag_no=? and id<>?)
                        or exists(select 1 from asset.equipment_import_receipt where action='CREATED' and tag_no=?)
                    """,
                            Boolean.class,
                            location.id(),
                            location.id(),
                            tag,
                            location.id(),
                            tag)))
                throw new Invalid("tagNo", "位号不满足首次建库条件；已建档请按设备编码和版本维护，原批重传请核对批次及内容");
        }

        String identity =
                ImportFingerprint.of(
                        rowHash,
                        classification.id().toString(),
                        Integer.toString(classification.version()),
                        location.id().toString(),
                        Integer.toString(location.version()),
                        location.effectiveOwnerOrgId().toString(),
                        Objects.toString(location.parentId(), null),
                        Objects.toString(location.unitId(), null),
                        equipment == null ? null : equipment.id().toString(),
                        equipment == null ? null : Integer.toString(equipment.version()),
                        Objects.toString(installation, null));
        if (prior != null)
            return new Plan(
                    "REPLAYED", identity, rowHash, location, equipment, installation, null, null);

        String maker = value(row, "manufacturerName"), model = value(row, "modelName");
        if ((maker == null) != (model == null) || (sheet.initial() && maker == null))
            throw new Invalid("modelName", "制造商名称和型号编号必须成对填写");
        var selected =
                maker == null
                        ? null
                        : model(maker, model, classification.id(), context.confirming());
        var original = equipment == null ? null : equipments.facts(equipment.id());
        if (original != null && !original.equipment().equals(equipment.withActions(List.of())))
            throw new Invalid("version", "读取期间设备已变化，请重新核对");
        if (selected != null)
            identity =
                    ImportFingerprint.of(
                            identity,
                            selected.maker().toString(),
                            selected.model().toString(),
                            Integer.toString(selected.makerVersion()),
                            Integer.toString(selected.modelVersion()));

        var command =
                inputs.build(
                        row,
                        sheet,
                        location,
                        original,
                        selected == null ? null : selected.maker(),
                        selected == null ? null : selected.model());
        if (command.serial() != null
                && Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                """
                select exists(select 1 from asset.equipment
                    where manufacturer_id=? and model_id=? and serial_no=? and id is distinct from ?::uuid)
                """,
                                Boolean.class,
                                selected == null ? original.manufacturerId() : selected.maker(),
                                selected == null ? original.modelId() : selected.model(),
                                command.serial(),
                                equipment == null ? null : equipment.id())))
            throw new Invalid("serialNo", "该制造商和型号的出厂编号不可用，请核对");
        return new Plan(
                sheet.initial() ? "CREATED" : "UPDATED",
                identity,
                rowHash,
                location,
                equipment,
                installation,
                command.create(),
                command.update());
    }

    private static int version(String input) {
        if (input != null && input.matches("[0-9]{1,10}")) {
            try {
                return Integer.parseInt(input);
            } catch (NumberFormatException ignored) {
                /* 按无效版本处理 */
            }
        }
        throw new Invalid("version", "请填写当前设备的非负整数版本");
    }

    private LocationRef location(String tag, boolean lock) {
        var found = locations.byTag(tag).orElseThrow(() -> new Invalid("tagNo", "位号不存在、已停用或不可见"));
        if (!Set.of("TAG", "SUB_TAG").contains(found.nodeType())
                || found.effectiveOwnerOrgId() == null)
            throw new Invalid("tagNo", "请选择已确定属地的可安装位号");
        if (lock) {
            jdbc.queryForObject(
                    "select id from asset.location where id=? for update", UUID.class, found.id());
            if (!found.equals(locations.get(found.id())))
                throw new Invalid("tagNo", "位号信息已变化，请重新核对");
        }
        return found;
    }

    private EquipmentRef equipment(String code, ImportContext context) {
        var ids =
                jdbc.queryForList(
                        "select id from asset.equipment where equip_code=?", UUID.class, code);
        if (ids.size() != 1 || !access.canRead("EQUIPMENT", ids.getFirst()))
            throw new Invalid("equipCode", "设备不存在或不在可操作范围");
        var device = equipments.get(ids.getFirst());
        if (!code.equals(device.equipCode())) throw new Invalid("equipCode", "设备编码已变化，请重新核对");
        requireWrite(
                context.operatorId(),
                device.id(),
                device.ownerOrgId(),
                device.specialtyCode(),
                device.domainCode());
        if (context.confirming()
                && !context.operatorId()
                        .equals(guard.lockForEdit(device.id(), device.version()).actorId()))
            throw denied();
        return device;
    }

    private void requireWrite(UUID user, UUID id, UUID owner, String specialty, String domain) {
        ScopeFilter writable = scopes.scopeOf(user, "EQUIPMENT", true);
        if (writable == null
                || !user.equals(writable.userId())
                || !"EQUIPMENT".equals(writable.docType())) throw denied();
        if (owner == null
                || !writable.includesDocument(
                        id,
                        new DocumentScope(Set.of(owner), specialty, domain, true, true, true),
                        true)) throw new Invalid("tagNo", "设备或拟建档属地不在可操作范围");
    }

    private Model model(String maker, String model, UUID classId, boolean lock) {
        var selected =
                jdbc.query(
                        """
            select a.id,m.id,a.version,m.version from asset.manufacturer a join asset.model m on m.manufacturer_id=a.id
            where a.name=? and m.model_no=? and m.class_id=? and a.enabled and m.enabled
            """,
                        (r, n) ->
                                new Model(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getInt(3),
                                        r.getInt(4)),
                        maker,
                        model,
                        classId);
        if (selected.size() != 1) throw new Invalid("modelName", "请核对制造商、型号编号、启用状态与所选子类");
        var chosen = selected.getFirst();
        if (lock) {
            int makerVersion =
                    jdbc.queryForObject(
                            "select version from asset.manufacturer where id=? for share",
                            Integer.class,
                            chosen.maker());
            int modelVersion =
                    jdbc.queryForObject(
                            "select version from asset.model where id=? for share",
                            Integer.class,
                            chosen.model());
            if (makerVersion != chosen.makerVersion() || modelVersion != chosen.modelVersion())
                throw new Invalid("modelName", "制造商或型号已变化");
        }
        return chosen;
    }

    private UUID installation(UUID id, UUID location, boolean lock) {
        var active =
                jdbc.queryForList(
                        """
            select case when equipment_id=? and location_id=? then id end
            from asset.install_hist where (equipment_id=? or location_id=?) and removed_at is null
            """,
                        UUID.class,
                        id,
                        location,
                        id,
                        location);
        if (active.size() != 1 || active.getFirst() == null)
            throw new Invalid("tagNo", "当前安装记录不唯一或已拆下，请核对安装履历");
        UUID installation = active.getFirst();
        if (lock
                && jdbc.queryForList(
                                        "select id from asset.install_hist where id=? and removed_at is null for share",
                                        UUID.class,
                                        installation)
                                .size()
                        != 1) throw new Invalid("tagNo", "安装关系已变化，请重新核对");
        return installation;
    }

    private static String rowHash(ImportRow row, Sheet sheet) {
        var parts = new ArrayList<String>();
        parts.add(sheet.marker());
        parts.add(sheet.batch());
        new TreeMap<>(row.values())
                .forEach(
                        (key, raw) -> {
                            if (raw != null && !raw.toString().isBlank()) {
                                parts.add(key);
                                parts.add(raw.toString());
                            }
                        });
        return ImportFingerprint.of(parts.toArray(String[]::new));
    }

    // Q-635：从本人的原始工作簿或任务回执还原映射，原存档不追加可长期下载的敏感提示。
    ImportDef.Review review(UUID actor, UUID job, String sourceHash) {
        var denied = new ImportDef.Review(false, Map.of());
        if (sourceHash == null) return denied;
        record Mapping(
                String sheet,
                int row,
                String tag,
                String code,
                UUID original,
                UUID location,
                UUID installation,
                UUID current,
                UUID currentInstallation) {}
        var mappings =
                jdbc.query(
                        """
            select distinct r.sheet_name,r.row_no,r.tag_no,r.equip_code,r.equipment_id,r.location_id,r.installation_id,
                   h.equipment_id,h.id
            from asset.equipment_import_receipt r
            left join asset.install_hist h on h.location_id=r.location_id and h.removed_at is null
            where r.created_by=? and (r.job_id=? or r.source_sha256=?)
            """,
                        (rs, n) ->
                                new Mapping(
                                        rs.getString(1),
                                        rs.getInt(2),
                                        rs.getString(3),
                                        rs.getString(4),
                                        rs.getObject(5, UUID.class),
                                        rs.getObject(6, UUID.class),
                                        rs.getObject(7, UUID.class),
                                        rs.getObject(8, UUID.class),
                                        rs.getObject(9, UUID.class)),
                        actor,
                        job,
                        sourceHash);
        var notes = new HashMap<ImportDef.IssuePosition, String>();
        for (var mapping : mappings) {
            if (!access.canRead("EQUIPMENT", mapping.original())
                    || !access.canRead("ASSET_LOCATION", mapping.location())
                    || (mapping.current() != null
                            && !access.canRead("EQUIPMENT", mapping.current()))) return denied;
            if (!mapping.installation().equals(mapping.currentInstallation())) {
                var key = new ImportDef.IssuePosition(mapping.sheet(), mapping.row());
                String change =
                        mapping.current() == null
                                ? "当前已拆下"
                                : mapping.original().equals(mapping.current())
                                        ? "安装记录已更换"
                                        : "当前已换装其他设备";
                var note = "原位号 " + mapping.tag() + " 对应 " + mapping.code() + "，" + change + "。";
                if (notes.putIfAbsent(key, note) != null) return denied;
            }
        }
        return new ImportDef.Review(true, notes);
    }

    private Receipt receipt(UUID actor, String hash) {
        var rows =
                jdbc.query(
                        """
            select equipment_id,equip_code,written_version,location_id,installation_id
            from asset.equipment_import_receipt where created_by=? and row_sha256=? and action in ('CREATED','UPDATED')
            """,
                        (r, n) ->
                                new Receipt(
                                        r.getObject(1, UUID.class),
                                        r.getString(2),
                                        r.getInt(3),
                                        r.getObject(4, UUID.class),
                                        r.getObject(5, UUID.class)),
                        actor,
                        hash);
        if (rows.size() > 1) throw new Invalid("equipCode", "原任务回执不唯一，请核对建库批次");
        return rows.isEmpty() ? null : rows.getFirst();
    }

    void record(
            ImportRow row,
            ImportContext context,
            Sheet sheet,
            Plan plan,
            UUID id,
            String code,
            int version) {
        var installation = installation(id, plan.location().id(), true);
        if (plan.installation() != null && !plan.installation().equals(installation))
            throw new Invalid("tagNo", "安装关系已变化");
        jdbc.update(
                """
            insert into asset.equipment_import_receipt(
                created_at,created_by,job_id,source_sha256,sheet_index,sheet_name,row_no,row_sha256,batch_code,tag_no,
                equipment_id,equip_code,location_id,installation_id,written_version,action)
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
                sheet.batch(),
                plan.location().tagNo(),
                id,
                code,
                plan.location().id(),
                installation,
                version,
                plan.action());
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}

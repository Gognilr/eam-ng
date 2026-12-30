package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.EquipmentImportDef.value;

import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import com.plant.eam.common.security.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** B01 §10。仅按 T13 明确的原归属和部件名称核对，不推断日常维护的重复策略。 */
@Component
@NoDataScope(reason = "设备复用 T07 原回执和当前安装的读写范围；型号按分类独立检查；回执限本人")
final class BomImportDef implements ImportDef, ImportIssueReview {
    private static final int PART_NAME_LENGTH = 100;
    private static final int PART_CODE_LENGTH = 60;
    private static final int UNIT_LENGTH = 20;
    private static final int RAW_CELL_LENGTH = 256;

    static final List<String> EQUIPMENT =
            List.of("asset:bom:edit", "asset:equipment:view", "asset:location:view");
    private final JdbcTemplate db;
    private final PermissionApi permissions;
    private final DataScopeChecker scope;
    private final CriticalityImportAccess devices;
    private final AuditApi audit;
    private final Clock clock;

    BomImportDef(
            JdbcTemplate db,
            PermissionApi permissions,
            DataScopeChecker scope,
            CriticalityImportAccess devices,
            AuditApi audit,
            Clock clock) {
        this.db = db;
        this.permissions = permissions;
        this.scope = scope;
        this.devices = devices;
        this.audit = audit;
        this.clock = clock;
    }

    public String code() {
        return "T13_BOM";
    }

    public String name() {
        return "设备或型号配件清单";
    }

    public List<String> requiredPermissions() {
        return List.of("asset:bom:edit");
    }

    public List<String> dependsOn() {
        return List.of("T06_MODEL", "T07_EQUIPMENT");
    }

    public List<String> uniqueKey() {
        return List.of("partName");
    }

    public List<ImportParam> params() {
        return List.of(
                new ImportParam(
                        "ownerType",
                        "归属类型",
                        ImportValueType.CODE,
                        true,
                        null,
                        "EQUIPMENT 设备，MODEL 型号"),
                new ImportParam(
                        "batchCode",
                        "本人 T07 原批次",
                        ImportValueType.TEXT,
                        false,
                        null,
                        "仅设备首建填写，维护和型号留空"));
    }

    private record Sheet(boolean model, String batch, String marker) {}

    private Sheet sheet(Map<String, Object> params) {
        var type = Objects.toString(params.get("ownerType"), "");
        String batch = Objects.toString(params.get("batchCode"), "");
        if (!Set.of("MODEL", "EQUIPMENT").contains(type)
                || (!batch.isEmpty()
                        && ("MODEL".equals(type)
                                || !batch.matches("[A-Za-z0-9_.\\p{IsHan}-]{1,64}"))))
            throw new BizException(CommonErrors.BAD_REQUEST);
        return new Sheet(
                "MODEL".equals(type),
                batch.isEmpty() ? null : batch,
                "template_" + ImportFingerprint.of(code(), type, batch));
    }

    private ImportColumn column(String key, String label, boolean required, String help) {
        return new ImportColumn(key, label, ImportValueType.TEXT, required, null, null, help);
    }

    public List<ImportColumn> columns(Map<String, Object> params) {
        var sheet = sheet(params);
        var list = new ArrayList<ImportColumn>();
        if (sheet.model()) {
            list.add(column("manufacturerName", "制造商", true, "原制造商全称"));
            list.add(column("modelNo", "型号编号", true, "仅关联本型号"));
        } else {
            list.add(column("tagNo", "核对位号", true, "必须仍是原安装"));
            if (sheet.batch() == null) list.add(column("equipCode", "永久设备编码", true, "不可用位号替代"));
        }
        if (sheet.batch() == null) list.add(column("parentVersion", "设备或型号版本", true, "查看当前版本"));
        list.add(column("partName", "部件名称", true, "按原归属和名称精确核对"));
        list.add(
                column(
                        "intent",
                        "操作",
                        true,
                        sheet.batch() == null ? "CREATE 新增或 UPDATE 更新" : "CREATE 新增"));
        list.add(column("lineVersion", "明细版本", false, "更新必填，新增留空"));
        list.add(column("u8Code", "U8 存货编码", false, "按文本保留，不代表库存"));
        list.add(column("qty", "用量", false, "非负，最多四位小数，更新空白保留原值"));
        list.add(column("unit", "单位", false, "不换算"));
        list.add(column("keySpare", "关键备件", true, "是或否"));
        list.add(column("minimum", "最低储备量", false, "非负，最多四位小数"));
        list.add(column(sheet.marker(), "模板校验", false, "留空并保留此列"));
        return List.copyOf(list);
    }

    public List<String> duplicateKeys(ImportRow row, ImportContext c) {
        return List.of(
                ImportFingerprint.of(
                        value(row, "manufacturerName"),
                        value(row, "modelNo"),
                        value(row, "tagNo"),
                        value(row, "partName")));
    }

    static BigDecimal quantity(String raw) {
        if (raw == null) return null;
        if (!raw.matches("[0-9]{1,10}([.][0-9]{1,4})?")) throw new IllegalArgumentException();
        return new BigDecimal(raw);
    }

    private static Integer version(String raw) {
        if (raw == null) return null;
        if (!raw.matches("[0-9]{1,10}")) throw new IllegalArgumentException();
        return Integer.valueOf(raw);
    }

    private void require(UUID actor, boolean model) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || !user.userId().equals(actor)) throw new BizException(CommonErrors.ACCESS_DENIED);
        for (var key : model ? List.of("asset:bom:edit", "asset:class:view") : EQUIPMENT)
            if (!permissions.has(actor, key)) throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private record Parent(
            UUID id, int version, UUID installation, UUID classification, String binding) {}

    private Parent parent(Sheet sheet, ImportRow row, ImportContext c) {
        require(c.operatorId(), sheet.model());
        var expected = version(value(row, "parentVersion"));
        if (sheet.model()) {
            var ids =
                    db.queryForList(
                            """
                select m.id from asset.model m join asset.manufacturer f on f.id=m.manufacturer_id
                where m.model_no=? and f.name=? and m.enabled and f.enabled
                """,
                            UUID.class,
                            value(row, "modelNo"),
                            value(row, "manufacturerName"));
            if (ids.size() != 1) throw new IllegalArgumentException();
            var rows =
                    db.query(
                            c.confirming()
                                    ? """
                select m.class_id,m.version,f.version,k.version from asset.model m
                join asset.manufacturer f on f.id=m.manufacturer_id join asset.equip_class k on k.id=m.class_id
                where m.id=? and m.model_no=? and f.name=? and m.enabled and f.enabled and k.enabled
                for update of m for share of f,k
                """
                                    : """
                select m.class_id,m.version,f.version,k.version from asset.model m
                join asset.manufacturer f on f.id=m.manufacturer_id join asset.equip_class k on k.id=m.class_id
                where m.id=? and m.model_no=? and f.name=? and m.enabled and f.enabled and k.enabled
                """,
                            (r, n) ->
                                    new Object[] {
                                        r.getObject(1, UUID.class),
                                        r.getInt(2),
                                        r.getInt(3),
                                        r.getInt(4)
                                    },
                            ids.getFirst(),
                            value(row, "modelNo"),
                            value(row, "manufacturerName"));
            if (rows.size() != 1 || !Objects.equals(expected, rows.getFirst()[1]))
                throw new IllegalArgumentException();
            var id = (UUID) rows.getFirst()[0];
            scope.requireRead("ASSET_CLASS", id);
            scope.requireWrite("ASSET_CLASS", id);
            return new Parent(ids.getFirst(), expected, null, id, Arrays.toString(rows.getFirst()));
        }
        if (sheet.batch() == null && (expected == null || value(row, "equipCode") == null))
            throw new IllegalArgumentException();
        String tag = value(row, "tagNo");
        if (tag == null
                || !tag.matches("[A-Z0-9-]{1,50}")
                || (sheet.batch() == null && !value(row, "equipCode").matches("EQ[0-9]{7}")))
            throw new IllegalArgumentException();
        var target =
                devices.bom(
                        c.operatorId(),
                        sheet.batch(),
                        value(row, "equipCode"),
                        expected,
                        value(row, "tagNo"),
                        c.confirming());
        var d = target.device();
        if (d.version() != target.expected()) throw new IllegalArgumentException();
        return new Parent(
                d.id(),
                d.version(),
                target.installation().id(),
                d.classification(),
                ImportFingerprint.of(
                        d.owner().toString(),
                        d.location().toString(),
                        Integer.toString(target.positionVersion()),
                        d.classification().toString(),
                        Integer.toString(d.classVersion()),
                        Objects.toString(target.origin())));
    }

    private record Detail(UUID id, int version) {}

    private record Plan(
            Sheet sheet,
            Parent parent,
            String name,
            String code,
            BigDecimal qty,
            String unit,
            boolean key,
            BigDecimal minimum,
            String hash,
            Detail detail,
            UUID priorAudit,
            RowResult result) {}

    private record Receipt(Detail detail, String parentHash, UUID auditId) {}

    private Plan plan(ImportRow row, ImportContext c) {
        var sheet = sheet(c.params());
        if (!row.values().containsKey(sheet.marker())
                || !c.fileIds(row).isEmpty()
                || c.jobId() == null
                || c.sourceHash() == null) throw new IllegalArgumentException();
        String name = value(row, "partName"),
                code = value(row, "u8Code"),
                unit = value(row, "unit");
        if (name == null
                || name.length() > PART_NAME_LENGTH
                || !name.equals(name.strip())
                || (code != null && code.length() > PART_CODE_LENGTH)
                || (unit != null && unit.length() > UNIT_LENGTH)
                || value(row, "keySpare") == null) throw new IllegalArgumentException();
        var qty = quantity(value(row, "qty"));
        var minimum = quantity(value(row, "minimum"));
        boolean key = EquipmentImportTemplate.parseBoolean(value(row, "keySpare"));
        var expected = version(value(row, "lineVersion"));
        boolean create = "CREATE".equals(value(row, "intent"));
        if (create
                ? expected != null
                : !"UPDATE".equals(value(row, "intent"))
                        || expected == null
                        || sheet.batch() != null) throw new IllegalArgumentException();
        var input = new ArrayList<String>();
        for (var col : columns(c.params())) {
            input.add(col.code());
            input.add(value(row, col.code()));
        }
        var hash = ImportFingerprint.of(input.toArray(String[]::new));
        var parent = parent(sheet, row, c);
        if (!c.confirming()) {
            var category = sheet.model() ? parent.classification() : null;
            db.update(
                    """
                insert into asset.bom_import_scope(created_at,created_by,job_id,source_sha256,
                    equipment_id,installation_id,class_id)
                values(?,?,?,?,?,?,?) on conflict(job_id,equipment_id,installation_id,class_id) do nothing
                """,
                    OffsetDateTime.now(clock),
                    c.operatorId(),
                    c.jobId(),
                    c.sourceHash(),
                    sheet.model() ? null : parent.id(),
                    parent.installation(),
                    category);
        }
        var details =
                db.query(
                        c.confirming()
                                ? """
            select id,version from asset.equipment_bom where (equipment_id=? or model_id=?)
              and part_name=? and deleted_at is null for update
            """
                                : """
            select id,version from asset.equipment_bom where (equipment_id=? or model_id=?)
              and part_name=? and deleted_at is null
            """,
                        (r, n) -> new Detail(r.getObject(1, UUID.class), r.getInt(2)),
                        sheet.model() ? null : parent.id(),
                        sheet.model() ? parent.id() : null,
                        name);
        var prior =
                db.query(
                        """
            select bom_id,written_version,parent_sha256,audit_id from asset.bom_import_receipt
            where created_by=? and row_sha256=? and not replayed
            """,
                        (r, n) ->
                                new Receipt(
                                        new Detail(r.getObject(1, UUID.class), r.getInt(2)),
                                        r.getString(3),
                                        r.getObject(4, UUID.class)),
                        c.operatorId(),
                        hash);
        if (details.size() > 1
                || prior.size() > 1
                || (!prior.isEmpty()
                        && (!prior.getFirst()
                                        .parentHash()
                                        .equals(ImportFingerprint.of(parent.toString()))
                                || !List.of(prior.getFirst().detail()).equals(details))))
            throw new IllegalArgumentException();
        var detail = details.isEmpty() ? null : details.getFirst();
        if (prior.isEmpty()
                && (create ? detail != null : detail == null || detail.version() != expected))
            throw new IllegalArgumentException();
        var action = !prior.isEmpty() ? "REPLAYED" : create ? "CREATED" : "UPDATED";
        return new Plan(
                sheet,
                parent,
                name,
                code,
                qty,
                unit,
                key,
                minimum,
                hash,
                detail,
                prior.isEmpty() ? null : prior.getFirst().auditId(),
                new RowResult(
                        List.of(),
                        action,
                        ImportFingerprint.of(hash, parent.toString(), Objects.toString(detail))));
    }

    public RowResult validate(ImportRow row, ImportContext c) {
        try {
            return plan(row, c).result();
        } catch (IllegalArgumentException | BizException | CriticalityImportDef.Invalid error) {
            return new RowResult(
                    List.of(new ImportFieldError(null, "请核对归属与范围、原批安装、设备或型号及明细版本、同名部件、非负四位数量和操作")));
        }
    }

    public PreparedWrite prepareWrite(ImportRow row, ImportContext c) {
        if (!c.confirming()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw new BizException(CommonErrors.ACCESS_DENIED);
        try {
            var plan = plan(row, c);
            return new PreparedWrite(plan.result(), () -> write(row, c, plan));
        } catch (IllegalArgumentException | BizException | CriticalityImportDef.Invalid error) {
            return new PreparedWrite(
                    new RowResult(List.of(new ImportFieldError(null, "原归属、范围、安装或版本已变化，请重新预校验"))),
                    () -> {
                        throw new BizException(CommonErrors.VERSION_CONFLICT);
                    });
        }
    }

    public UpsertResult upsert(ImportRow row, ImportContext c) {
        return prepareWrite(row, c).write().get();
    }

    private UpsertResult write(ImportRow row, ImportContext c, Plan p) {
        var parent = p.parent();
        var actor = c.operatorId();
        var now = OffsetDateTime.now(clock);
        boolean replay = p.result().action().equals("REPLAYED");
        var detail = p.detail();
        if (detail == null) {
            var id =
                    db.queryForObject(
                            """
                insert into asset.equipment_bom(created_by,created_at,equipment_id,model_id,part_name,
                    u8_inv_code,qty,unit,key_spare,min_stock_qty) values(?,?,?,?,?,?,?,?,?,?) returning id
                """,
                            UUID.class,
                            actor,
                            now,
                            p.sheet().model() ? null : parent.id(),
                            p.sheet().model() ? parent.id() : null,
                            p.name(),
                            p.code(),
                            p.qty(),
                            p.unit(),
                            p.key(),
                            p.minimum());
            detail = new Detail(id, 0);
        } else if (!replay) {
            if (db.update(
                            """
                update asset.equipment_bom set updated_by=?,updated_at=?,version=version+1,
                    u8_inv_code=coalesce(?,u8_inv_code),qty=coalesce(?,qty),unit=coalesce(?,unit),
                    key_spare=?,min_stock_qty=coalesce(?,min_stock_qty)
                where id=? and version=? and deleted_at is null
                """,
                            actor,
                            now,
                            p.code(),
                            p.qty(),
                            p.unit(),
                            p.key(),
                            p.minimum(),
                            detail.id(),
                            detail.version())
                    != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
            detail = new Detail(detail.id(), detail.version() + 1);
        }
        // 重传只把本次原始行关联到原写入审计，不改业务明细。
        UUID auditId =
                replay
                        ? p.priorAudit()
                        : audit.log(
                                new AuditCommand(
                                        "BUSINESS",
                                        "asset.bom.import",
                                        "asset",
                                        "EQUIPMENT_BOM",
                                        detail.id(),
                                        actor,
                                        null,
                                        "导入配件关联",
                                        Map.of(
                                                "jobId",
                                                c.jobId(),
                                                "version",
                                                detail.version(),
                                                "parentId",
                                                parent.id(),
                                                "action",
                                                p.result().action())));
        if (auditId == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        db.update(
                """
                insert into asset.bom_import_receipt(created_by,created_at,job_id,source_sha256,
                sheet_index,sheet_name,row_no,row_sha256,parent_sha256,replayed,bom_id,parent_id,parent_version,
                installation_id,written_version,audit_id)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,
                actor,
                now,
                c.jobId(),
                c.sourceHash(),
                row.sheetIndex(),
                row.sheetName(),
                row.rowNumber(),
                p.hash(),
                ImportFingerprint.of(parent.toString()),
                replay,
                detail.id(),
                parent.id(),
                parent.version(),
                parent.installation(),
                detail.version(),
                auditId);
        var auth = SecurityContextHolder.getContext().getAuthentication();
        var written = detail;
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly
                                || auth != SecurityContextHolder.getContext().getAuthentication()
                                || !parent.equals(parent(p.sheet(), row, c))
                                || !Boolean.TRUE.equals(
                                        db.queryForObject(
                                                """
                            select exists(select 1 from asset.equipment_bom
                            where id=? and version=? and part_name=? and deleted_at is null
                            and equipment_id is not distinct from ?::uuid and model_id is not distinct from ?::uuid)
                            """,
                                                Boolean.class,
                                                written.id(),
                                                written.version(),
                                                p.name(),
                                                p.sheet().model() ? null : parent.id(),
                                                p.sheet().model() ? parent.id() : null)))
                            throw new BizException(CommonErrors.VERSION_CONFLICT);
                    }
                });
        return new UpsertResult(
                detail.id(),
                p.detail() == null,
                Map.of(
                        "lineVersion",
                        detail.version(),
                        "parentVersion",
                        parent.version(),
                        "action",
                        p.result().action()),
                replay);
    }

    public ImportRow issueSource(ImportRow row, Map<String, Object> params) {
        var target = sheet(params);
        var values = new HashMap<String, Object>();
        values.put("ownerType", target.model() ? "MODEL" : "EQUIPMENT");
        if (target.batch() != null) values.put("batchCode", target.batch());
        for (var key : List.of("tagNo", "equipCode", "manufacturerName", "modelNo")) {
            var raw = value(row, key);
            if (raw != null && raw.length() <= RAW_CELL_LENGTH) values.put(key, raw);
        }
        return new ImportRow(row.sheetIndex(), row.sheetName(), row.rowNumber(), values);
    }

    public Review reviewIssues(UUID actor, List<ImportRow> sources) {
        var denied = new Review(false, Map.of());
        for (var row : sources) {
            var target = sheet(row.values());
            require(actor, target.model());
            if (target.model()) {
                var classes =
                        db.queryForList(
                                """
                    select m.class_id from asset.model m join asset.manufacturer f on f.id=m.manufacturer_id
                    where m.model_no=? and f.name=?
                    """,
                                UUID.class,
                                value(row, "modelNo"),
                                value(row, "manufacturerName"));
                for (var cls : classes) if (!scope.canRead("ASSET_CLASS", cls)) return denied;
            } else {
                var tag = value(row, "tagNo");
                var ids =
                        db.queryForList(
                                """
                    select id from asset.equipment where equip_code=? or location_id in
                        (select id from asset.location where tag_no=?)
                    union select equipment_id from asset.equipment_import_receipt
                        where created_by=? and batch_code=? and tag_no=? and action='CREATED'
                    """,
                                UUID.class,
                                value(row, "equipCode"),
                                tag,
                                actor,
                                target.batch(),
                                tag);
                for (var id : ids) if (!scope.canRead("EQUIPMENT", id)) return denied;
                for (var id :
                        db.queryForList(
                                "select id from asset.location where tag_no=?", UUID.class, tag))
                    if (!scope.canRead("ASSET_LOCATION", id)) return denied;
            }
        }
        return new Review(true, Map.of());
    }

    public Review review(UUID actor, UUID job, String hash) {
        if (hash == null || job == null) return new Review(false, Map.of());
        record Preview(UUID equipment, UUID category, UUID position, UUID current, UUID movedTo) {}
        var previews =
                db.query(
                        """
            select distinct s.equipment_id,s.class_id,h.location_id,i.equipment_id,e.location_id
            from asset.bom_import_scope s
            left join asset.install_hist h on h.id=s.installation_id
            left join asset.install_hist i on i.location_id=h.location_id and i.removed_at is null
            left join asset.equipment e on e.id=s.equipment_id
            where s.created_by=? and (s.job_id=? or s.source_sha256=?)
            """,
                        (r, n) ->
                                new Preview(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getObject(3, UUID.class),
                                        r.getObject(4, UUID.class),
                                        r.getObject(5, UUID.class)),
                        actor,
                        job,
                        hash);
        for (var ref : previews) {
            require(actor, ref.equipment() == null);
            if (ref.equipment() == null
                    ? !scope.canRead("ASSET_CLASS", ref.category())
                    : !scope.canRead("EQUIPMENT", ref.equipment())
                            || !scope.canRead("ASSET_LOCATION", ref.position())
                            || ref.current() != null && !scope.canRead("EQUIPMENT", ref.current())
                            || ref.movedTo() != null
                                    && !scope.canRead("ASSET_LOCATION", ref.movedTo()))
                return new Review(false, Map.of());
        }
        record Reference(
                UUID device,
                UUID category,
                UUID location,
                UUID current,
                boolean changed,
                String sheet,
                int row) {}
        var refs =
                db.query(
                        """
            select distinct b.equipment_id,m.class_id,h.location_id,i.equipment_id,
                h.id is distinct from i.id,r.sheet_name,r.row_no
            from asset.bom_import_receipt r join asset.equipment_bom b on b.id=r.bom_id
            left join asset.model m on m.id=b.model_id left join asset.install_hist h on h.id=r.installation_id
            left join asset.install_hist i on i.location_id=h.location_id and i.removed_at is null
            where r.created_by=? and (r.job_id=? or r.source_sha256=?)
            """,
                        (r, n) ->
                                new Reference(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getObject(3, UUID.class),
                                        r.getObject(4, UUID.class),
                                        r.getBoolean(5),
                                        r.getString(6),
                                        r.getInt(7)),
                        actor,
                        job,
                        hash);
        var notes = new HashMap<IssuePosition, String>();
        for (var ref : refs) {
            require(actor, ref.device() == null);
            if (ref.device() == null
                    ? !scope.canRead("ASSET_CLASS", ref.category())
                    : !scope.canRead("EQUIPMENT", ref.device())
                            || !scope.canRead("ASSET_LOCATION", ref.location())
                            || ref.current() != null && !scope.canRead("EQUIPMENT", ref.current()))
                return new Review(false, Map.of());
            if (ref.changed())
                notes.put(new IssuePosition(ref.sheet(), ref.row()), "原安装已变动，配件清单仍归原实物。请核对安装履历。");
        }
        return new Review(true, notes);
    }
}

package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.EquipmentImportDef.value;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.EquipmentImportDef.*;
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
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** T10 只做首建。预览保留空位标识，原批审批和真正写入共用同一实物命令。 */
@Component
@NoDataScope(reason = "本人来源行，装置及单元读写核权，实物通过原建档和审批服务")
final class PipelineImportDef implements ImportDef, ImportIssueReview {
    private static final int PIPELINE_CODE_LENGTH = 20;

    private final EquipmentImportDef equipment;
    private final EquipmentImportResolver resolver;
    private final EquipmentMasterReviews reviews;
    private final LocationMaintenanceService positions;
    private final LocationApi locations;
    private final DataScopeChecker scope;
    private final PermissionApi permissions;
    private final JdbcTemplate db;
    private final Clock clock;

    PipelineImportDef(
            EquipmentImportDef equipment,
            EquipmentImportResolver resolver,
            EquipmentMasterReviews reviews,
            LocationMaintenanceService positions,
            LocationApi locations,
            DataScopeChecker scope,
            PermissionApi permissions,
            JdbcTemplate db,
            Clock clock) {
        this.equipment = equipment;
        this.resolver = resolver;
        this.reviews = reviews;
        this.positions = positions;
        this.locations = locations;
        this.scope = scope;
        this.permissions = permissions;
        this.db = db;
        this.clock = clock;
    }

    public String code() {
        return "T10_PIPELINE";
    }

    public String name() {
        return "压力管道建位与建档";
    }

    public List<String> dependsOn() {
        return equipment.dependsOn();
    }

    public List<String> uniqueKey() {
        return List.of("tagNo");
    }

    public List<String> requiredPermissions() {
        var keys = new ArrayList<>(equipment.requiredPermissions());
        keys.add("asset:location:edit");
        return List.copyOf(keys);
    }

    public List<ImportParam> params() {
        return List.of(
                equipment.params().getFirst(),
                new ImportParam(
                        "batchCode", "首建批次", ImportValueType.TEXT, true, null, "同一来源原样重传请沿用原批次"));
    }

    private Map<String, Object> initial(Map<String, Object> params) {
        var result = new HashMap<>(params);
        result.put("mode", "INITIAL");
        return result;
    }

    static boolean pipelineFields(Set<String> keys) {
        return keys.containsAll(
                Set.of(
                        "attr.startPoint",
                        "attr.endPoint",
                        "attr.medium",
                        "attr.nominalDiameter",
                        "attr.pipeGrade",
                        "attr.designPressure",
                        "attr.designTemperature",
                        "attr.operatingPressure",
                        "attr.operatingTemperature",
                        "attr.material",
                        "attr.insulation",
                        "attr.length",
                        "attr.corrosionFocus"));
    }

    private String marker(String key, Map<String, Object> params) {
        return "template_" + ImportFingerprint.of(code(), key, (String) params.get("batchCode"));
    }

    public List<ImportColumn> columns(Map<String, Object> params) {
        var result = new ArrayList<ImportColumn>();
        for (var entry :
                List.of(
                        Map.entry("unitCode", "装置编码"),
                        Map.entry("areaCode", "单元编码"),
                        Map.entry("positionCode", "新位置编码")))
            result.add(
                    new ImportColumn(
                            entry.getKey(),
                            entry.getValue(),
                            ImportValueType.CODE,
                            true,
                            null,
                            null,
                            "装置与单元必须已存在，新位置编码不可占用"));
        var keys = new HashSet<String>();
        for (var c : equipment.columns(initial(params))) {
            keys.add(c.code());
            if (c.code().startsWith("template_"))
                result.add(
                        new ImportColumn(
                                marker(c.code(), params),
                                c.name(),
                                c.type(),
                                false,
                                null,
                                null,
                                c.description()));
            else if (c.code().equals("tagNo"))
                result.add(
                        new ImportColumn(
                                "tagNo", "管线号", ImportValueType.CODE, true, null, null, "同时用作位号"));
            else result.add(c);
        }
        if (!pipelineFields(keys)) throw new BizException(CommonErrors.BAD_REQUEST);
        return List.copyOf(result);
    }

    public Map<String, Object> prepareReferences(List<ImportRow> rows, ImportContext context) {
        var original = initial(context.params());
        var refs =
                equipment.prepareReferences(
                        rows,
                        new ImportContext(original, context.operatorId(), context.references()));
        var sheet = (Sheet) refs.get("equipmentSheet");
        return Map.of(
                "pipelineSheet",
                new Sheet(
                        sheet.classification(),
                        sheet.template(),
                        true,
                        sheet.batch(),
                        marker(sheet.marker(), original)));
    }

    public List<String> duplicateKeys(ImportRow row, ImportContext context) {
        var keys = new ArrayList<>(equipment.duplicateKeys(row, context));
        if (value(row, "positionCode") != null) keys.add("position:" + value(row, "positionCode"));
        return keys;
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private void require(UUID actor) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || !user.userId().equals(actor)) throw denied();
        for (var key : requiredPermissions()) if (!permissions.has(actor, key)) throw denied();
    }

    private UUID reserved(
            ImportContext c, ImportRow row, LocationRef unit, LocationRef area, Sheet sheet) {
        if (!c.confirming()) {
            db.update(
                    """
                insert into asset.pipeline_position_plan(created_at,created_by,job_id,source_sha256,sheet_index,row_no,
                        unit_id,area_id,class_id,unit_code,area_code,position_code,tag_no)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?) on conflict(job_id,sheet_index,row_no) do nothing
                """,
                    OffsetDateTime.now(clock),
                    c.operatorId(),
                    c.jobId(),
                    c.sourceHash(),
                    row.sheetIndex(),
                    row.rowNumber(),
                    unit.id(),
                    area.id(),
                    sheet.classification().id(),
                    unit.code(),
                    area.code(),
                    value(row, "positionCode"),
                    value(row, "tagNo"));
        }
        var ids =
                db.queryForList(
                        """
            select id from asset.pipeline_position_plan where created_by=? and job_id=? and source_sha256=?
              and sheet_index=? and row_no=? and unit_id=? and area_id=? and class_id=?
              and unit_code=? and area_code=? and position_code=? and tag_no=?
            """,
                        UUID.class,
                        c.operatorId(),
                        c.jobId(),
                        c.sourceHash(),
                        row.sheetIndex(),
                        row.rowNumber(),
                        unit.id(),
                        area.id(),
                        sheet.classification().id(),
                        unit.code(),
                        area.code(),
                        value(row, "positionCode"),
                        value(row, "tagNo"));
        if (ids.size() != 1) throw denied();
        return ids.getFirst();
    }

    private LocationRef parent(String code, String type, boolean lock) {
        var ids =
                db.queryForList(
                        lock
                                ? "select id from asset.location where code=? and node_type=? and status='ACTIVE' for share"
                                : "select id from asset.location where code=? and node_type=? and status='ACTIVE'",
                        UUID.class,
                        code,
                        type);
        if (ids.size() != 1 || !scope.canRead("ASSET_LOCATION", ids.getFirst()))
            throw new Invalid(null, "请核对装置、单元和所在范围");
        var location = locations.get(ids.getFirst());
        if (type.equals("AREA")) scope.requireWrite("ASSET_LOCATION", location.id());
        return location;
    }

    private record Prepared(
            Sheet sheet, EquipmentImportResolver.Plan plan, LocationCreateRequest request) {
        RowResult checked() {
            return new RowResult(List.of(), plan.action(), plan.binding());
        }
    }

    private Prepared plan(ImportRow row, ImportContext c) {
        require(c.operatorId());
        if (c.jobId() == null
                || c.sourceHash() == null
                || !(c.references().get("pipelineSheet") instanceof Sheet sheet)) throw denied();
        if (!c.fileIds(row).isEmpty()) throw new Invalid(null, "管道建档不接收附件");
        var unit = parent(value(row, "unitCode"), "UNIT", c.confirming());
        var area = parent(value(row, "areaCode"), "AREA", c.confirming());
        if (!unit.id().equals(area.unitId()) || area.effectiveOwnerOrgId() == null)
            throw new Invalid("areaCode", "请核对单元与装置隶属关系和属地");
        String tag = value(row, "tagNo"), code = value(row, "positionCode");
        if (code == null || code.length() > PIPELINE_CODE_LENGTH || !code.equals(code.strip()))
            throw new Invalid("positionCode", "请填写不超过 20 个字符的独立位置编码");
        if (tag == null || !tag.matches("[A-Z0-9-]{1,50}"))
            throw new Invalid("tagNo", "管线号不符合位号格式");
        boolean occupied =
                Boolean.TRUE.equals(
                        db.queryForObject(
                                "select exists(select 1 from asset.location where code=? or tag_no=?)",
                                Boolean.class,
                                code,
                                tag));
        var planned =
                occupied
                        ? null
                        : new LocationRef(
                                reserved(c, row, unit, area, sheet),
                                area.id(),
                                "TAG",
                                code,
                                tag,
                                tag,
                                null,
                                area.depth() + 1,
                                null,
                                area.effectiveOwnerOrgId(),
                                unit.id(),
                                "ACTIVE",
                                null,
                                0,
                                null,
                                null,
                                null,
                                false,
                                "DESIGN",
                                null,
                                null,
                                0,
                                List.of());
        var result = resolver.plan(row, c, sheet, planned);
        if (occupied
                && (!"REPLAYED".equals(result.action())
                        || !code.equals(result.location().code())
                        || !area.id().equals(result.location().parentId())))
            throw new Invalid("positionCode", "位置或管线号已占用，请核对原批回执和安装履历");
        var binding =
                ImportFingerprint.of(
                        result.binding(),
                        unit.id().toString(),
                        Integer.toString(unit.version()),
                        area.id().toString(),
                        Integer.toString(area.version()));
        var bound =
                new EquipmentImportResolver.Plan(
                        result.action(),
                        binding,
                        result.rowHash(),
                        result.location(),
                        result.equipment(),
                        result.installation(),
                        result.create(),
                        null);
        return new Prepared(
                sheet,
                bound,
                new LocationCreateRequest(
                        code, "TAG", area.id(), null, tag, tag, null, null, null, false, "DESIGN",
                        null, null, 0));
    }

    public RowResult validate(ImportRow row, ImportContext c) {
        try {
            return plan(row, c).checked();
        } catch (Invalid error) {
            return new RowResult(error.errors);
        } catch (BizException error) {
            return new RowResult(List.of(new ImportFieldError(null, "请核对原件、模板和当前读写范围")));
        }
    }

    public boolean supportsMasterReview() {
        return true;
    }

    public List<UUID> masterReview(List<ImportRow> rows, ImportContext c, boolean submit) {
        if (!c.confirming()) throw denied();
        var lines = new ArrayList<EquipmentMasterReviews.Line>();
        for (var row : rows) {
            var prepared = plan(row, c);
            var line = prepared.plan();
            var leaf = prepared.sheet().classification();
            if (line.create() != null)
                lines.add(
                        reviews.creation(
                                equipment.origin(row, c, line),
                                line.location().effectiveOwnerOrgId(),
                                leaf.specialtyCode(),
                                leaf.domainCode(),
                                line.create()));
        }
        if (submit && !lines.isEmpty()) return List.of(reviews.submit(lines));
        lines.forEach(line -> reviews.verify(line, false));
        return List.of();
    }

    public PreparedWrite prepareWrite(ImportRow row, ImportContext c) {
        if (!c.confirming()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
        Prepared prepared;
        try {
            prepared = plan(row, c);
        } catch (Invalid invalid) {
            return new PreparedWrite(
                    new RowResult(invalid.errors),
                    () -> {
                        throw denied();
                    });
        } catch (BizException error) {
            return new PreparedWrite(
                    new RowResult(List.of(new ImportFieldError(null, "原件、位置、模板或范围已变，请重新预校验"))),
                    () -> {
                        throw denied();
                    });
        }
        return new PreparedWrite(
                prepared.checked(),
                () -> {
                    require(c.operatorId());
                    var line = prepared.plan();
                    if (line.create() != null) {
                        var planned = line.location();
                        var actual =
                                locations.get(
                                        positions.createPlanned(prepared.request(), planned.id()));
                        if (!planned.effectiveOwnerOrgId().equals(actual.effectiveOwnerOrgId())
                                || !planned.unitId().equals(actual.unitId())
                                || !planned.tagNo().equals(actual.tagNo())) throw denied();
                    }
                    var auth = SecurityContextHolder.getContext().getAuthentication();
                    var result = equipment.write(row, c, prepared.sheet(), line);
                    require(c.operatorId());
                    TransactionSynchronizationManager.registerSynchronization(
                            new TransactionSynchronization() {
                                @Override
                                public void beforeCommit(boolean readOnly) {
                                    if (readOnly
                                            || auth
                                                    != SecurityContextHolder.getContext()
                                                            .getAuthentication()) throw denied();
                                    require(c.operatorId());
                                    var location = line.location();
                                    scope.requireRead(
                                            "ASSET_CLASS", prepared.sheet().classification().id());
                                    scope.requireRead("ASSET_LOCATION", location.unitId());
                                    scope.requireRead("ASSET_LOCATION", location.parentId());
                                    scope.requireRead("ASSET_LOCATION", location.id());
                                    if (line.create() != null) {
                                        scope.requireWrite("ASSET_LOCATION", location.parentId());
                                        scope.requireWrite("ASSET_LOCATION", location.id());
                                    }
                                }
                            });
                    return result;
                });
    }

    public UpsertResult upsert(ImportRow row, ImportContext c) {
        return prepareWrite(row, c).write().get();
    }

    public Review review(UUID actor, UUID job, String hash) {
        require(actor);
        var refs =
                db.query(
                        """
            select distinct unit_id,area_id,class_id from asset.pipeline_position_plan
            where created_by=? and (job_id=? or source_sha256=?)
            """,
                        (rs, n) ->
                                List.of(
                                        rs.getObject(1, UUID.class),
                                        rs.getObject(2, UUID.class),
                                        rs.getObject(3, UUID.class)),
                        actor,
                        job,
                        hash);
        for (var ref : refs)
            if (!scope.canRead("ASSET_LOCATION", ref.get(0))
                    || !scope.canRead("ASSET_LOCATION", ref.get(1))
                    || !scope.canRead("ASSET_CLASS", ref.get(2)))
                return new Review(false, Map.of());
        return equipment.review(actor, job, hash);
    }

    public ImportRow issueSource(ImportRow row, Map<String, Object> params) {
        return equipment.issueSource(row, initial(params));
    }

    public Review reviewIssues(UUID actor, List<ImportRow> sources) {
        require(actor);
        return equipment.reviewIssues(actor, sources);
    }
}

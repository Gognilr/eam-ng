package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.attr.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** B01 §10 / Q-593：建库位号只在原批次内有意义，维护必须回到设备编码。 */
@Component
public class EquipmentImportDef implements ImportDef, ImportIssueReview {
    // 主数据标准 §5：T07 只接受第三级设备子类，模板绑定在该层。
    private static final int LEAF_CLASS_LEVEL = 3;

    private final EquipmentMasterReviews reviews;
    private final ClassificationApi classifications;
    private final AttrTemplateApi templates;
    private final ClassScopedValuesApi currentTemplate;
    private final EquipmentImportResolver resolver;
    private final EquipmentCreationService creation;
    private final EquipmentUpdateService changes;

    EquipmentImportDef(
            EquipmentMasterReviews reviews,
            ClassificationApi classifications,
            AttrTemplateApi templates,
            ClassScopedValuesApi currentTemplate,
            EquipmentImportResolver resolver,
            EquipmentCreationService creation,
            EquipmentUpdateService changes) {
        this.reviews = reviews;
        this.classifications = classifications;
        this.templates = templates;
        this.currentTemplate = currentTemplate;
        this.resolver = resolver;
        this.creation = creation;
        this.changes = changes;
    }

    @Override
    public String code() {
        return "T07_EQUIPMENT";
    }

    @Override
    public String name() {
        return "设备台账";
    }

    @Override
    public List<String> dependsOn() {
        return List.of("T04_LOCATION", "T06_MODEL");
    }

    @Override
    public List<String> requiredPermissions() {
        return List.of(
                "asset:equipment:view",
                "asset:equipment:edit",
                "asset:location:view",
                "asset:class:view");
    }

    @Override
    public List<String> uniqueKey() {
        return List.of("equipCode");
    }

    @Override
    public List<ImportParam> params() {
        return List.of(
                new ImportParam(
                        "classId", "设备子类", ImportValueType.UUID, true, null, "选择已发布参数模板的启用子类"),
                new ImportParam(
                        "mode",
                        "导入方式",
                        ImportValueType.CODE,
                        true,
                        null,
                        "INITIAL 首次建库或原批重传；UPDATE 按设备编码维护"),
                new ImportParam(
                        "batchCode",
                        "建库批次",
                        ImportValueType.TEXT,
                        false,
                        null,
                        "首建必填，重传须沿用原批次；按设备编码维护时不填"));
    }

    record Sheet(
            ClassificationRef classification,
            TemplateVersionRef template,
            boolean initial,
            String batch,
            String marker) {}

    private Sheet resolve(Map<String, Object> params) {
        if (!(params.get("classId") instanceof String raw)
                || !(params.get("mode") instanceof String mode)
                || !Set.of("INITIAL", "UPDATE").contains(mode)) throw bad();
        UUID classId;
        try {
            classId = UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw bad();
        }
        if (!classId.toString().equalsIgnoreCase(raw)) throw bad();
        boolean initial = "INITIAL".equals(mode);
        Object code = params.get("batchCode");
        if (code != null && !(code instanceof String)) throw bad();
        String batch = (String) code;
        if (initial
                ? (batch == null || !batch.matches("[A-Za-z0-9_.\\p{IsHan}-]{1,64}"))
                : (batch != null && !batch.isBlank())) throw bad();
        var leaf = classifications.get(classId);
        if (!leaf.enabled() || leaf.level() != LEAF_CLASS_LEVEL)
            throw new BizException(AssetErrors.CLASSIFICATION_ACTION_INVALID);
        var template =
                templates
                        .templateFor("EQUIP_CLASS", classId.toString())
                        .orElseThrow(
                                () -> new BizException(AssetErrors.EQUIPMENT_PARAMETERS_INVALID));
        String marker =
                "template_"
                        + ImportFingerprint.of(
                                code(), mode, classId.toString(), template.versionId().toString());
        return new Sheet(leaf, template, initial, initial ? batch : null, marker);
    }

    @Override
    public List<ImportColumn> columns(Map<String, Object> params) {
        var sheet = resolve(params);
        boolean create = sheet.initial();
        List<ImportColumn> columns = new ArrayList<>();
        columns.add(column("tagNo", "核对位号", ImportValueType.CODE, true, "必须为启用的规范位号，不可通过导入调拨或换装"));
        columns.add(
                column(
                        "equipCode",
                        "设备编码",
                        ImportValueType.CODE,
                        !create,
                        create ? "首建请留空" : "填写本次维护的永久编码"));
        columns.add(
                column(
                        "version",
                        "设备版本",
                        ImportValueType.INTEGER,
                        !create,
                        create ? "首建请留空" : "来自当前台账或上次成功回执，版本过期请重新核对"));
        columns.add(column("name", "设备名称", ImportValueType.TEXT, create, "维护时空白保留原值"));
        columns.add(column("manufacturerName", "制造商名称", ImportValueType.TEXT, create, "与型号编号成对填写"));
        columns.add(
                column("modelName", "型号编号", ImportValueType.TEXT, create, "所属制造商内的型号，须与所选子类一致"));
        columns.add(column("serialNo", "出厂编号", ImportValueType.TEXT, false, null));
        columns.add(column("manufactureDate", "出厂日期", ImportValueType.DATE, false, "YYYY-MM-DD"));
        columns.add(column("commissionDate", "投用日期", ImportValueType.DATE, false, "YYYY-MM-DD"));
        columns.add(
                column(
                        "useStatus",
                        "使用状态",
                        ImportValueType.CODE,
                        create,
                        create ? "RUNNING、STANDBY、UNDER_REPAIR、OUTSOURCED、IDLE" : "仅核对，不能变更状态"));
        columns.add(
                column(
                        "techStatus",
                        "技术状况",
                        ImportValueType.CODE,
                        create,
                        create ? "GOOD、DEFECTIVE、BAD" : "仅核对，不能变更状态"));
        columns.add(
                column(
                        "specialEquipment",
                        "是否特种设备",
                        ImportValueType.BOOLEAN,
                        create,
                        "是 / 否；为是时填写种类"));
        columns.add(
                new ImportColumn(
                        "seKindCode",
                        "特种设备种类",
                        ImportValueType.CODE,
                        false,
                        null,
                        "SE_CATALOG",
                        "选择根项"));
        columns.add(
                new ImportColumn(
                        "seCatalogCode",
                        "特种设备品种",
                        ImportValueType.CODE,
                        false,
                        null,
                        "SE_CATALOG",
                        "选择该种类下的末级项"));
        columns.add(
                new ImportColumn(
                        "assetCategoryCode",
                        "资产分类",
                        ImportValueType.CODE,
                        false,
                        null,
                        "ASSET_CATEGORY",
                        "资产域由所选设备子类决定，不允许以导入改变归属"));
        columns.add(column("finAssetNo", "财务资产编号", ImportValueType.TEXT, false, null));
        columns.add(column("remark", "备注", ImportValueType.TEXT, false, null));
        columns.addAll(EquipmentImportTemplate.columns(sheet.template(), create));
        columns.add(
                column(
                        sheet.marker(),
                        "模板校验",
                        ImportValueType.TEXT,
                        false,
                        "子类："
                                + sheet.classification().name()
                                + "，模板第 "
                                + sheet.template().versionNo()
                                + " 版。此列请保留并留空。"));
        return List.copyOf(columns);
    }

    private ImportColumn column(
            String code, String name, ImportValueType type, boolean required, String help) {
        return new ImportColumn(code, name, type, required, null, null, help);
    }

    @Override
    public Map<String, Object> prepareReferences(List<ImportRow> rows, ImportContext context) {
        var sheet = resolve(context.params());
        if (context.confirming()) {
            currentTemplate.requireFields(
                    sheet.classification().id(), sheet.template().versionId());
        }
        return Map.of("equipmentSheet", sheet);
    }

    @Override
    public List<String> duplicateKeys(ImportRow row, ImportContext context) {
        var keys = new ArrayList<String>();
        String tag = value(row, "tagNo"),
                equipment = value(row, "equipCode"),
                serial = EquipmentImportInputs.normalizedText(row, "serialNo");
        if (tag != null) keys.add("tag:" + tag);
        if (equipment != null) keys.add("equipment:" + equipment);
        if (serial != null
                && value(row, "modelName") != null
                && value(row, "manufacturerName") != null)
            keys.add(
                    "serial:"
                            + ImportFingerprint.of(
                                    value(row, "manufacturerName"),
                                    value(row, "modelName"),
                                    serial));
        return keys;
    }

    static String value(ImportRow row, String key) {
        var cell = row.values().get(key);
        return cell == null || cell.toString().isBlank() ? null : cell.toString();
    }

    static final class Invalid extends RuntimeException {
        final List<ImportFieldError> errors;

        Invalid(String key, String message) {
            this(List.of(new ImportFieldError(key, message)));
        }

        Invalid(List<ImportFieldError> errors) {
            this.errors = List.copyOf(errors);
        }
    }

    private Sheet sheet(ImportContext context) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || !user.userId().equals(context.operatorId())
                || context.jobId() == null
                || context.sourceHash() == null
                || !(context.references().get("equipmentSheet") instanceof Sheet sheet))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return sheet;
    }

    @Override
    public Review review(UUID actor, UUID job, String sourceHash) {
        if (!currentActor(actor)) return new Review(false, Map.of());
        return resolver.review(actor, job, sourceHash);
    }

    @Override
    public ImportRow issueSource(ImportRow row, Map<String, Object> params) {
        return EquipmentImportResolver.issueSource(row, params);
    }

    @Override
    public Review reviewIssues(UUID actor, List<ImportRow> sources) {
        if (!currentActor(actor)) return new Review(false, Map.of());
        return resolver.reviewIssues(actor, sources);
    }

    private boolean currentActor(UUID actor) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null
                && auth.isAuthenticated()
                && auth.getPrincipal() instanceof UserPrincipal user
                && user.userId().equals(actor);
    }

    @Override
    public RowResult validate(ImportRow row, ImportContext context) {
        try {
            var plan = resolver.plan(row, context, sheet(context));
            return new RowResult(List.of(), plan.action(), plan.binding());
        } catch (Invalid e) {
            return new RowResult(e.errors);
        }
    }

    @Override
    public boolean supportsMasterReview() {
        return true;
    }

    String origin(ImportRow row, ImportContext context, EquipmentImportResolver.Plan plan) {
        return (context.references().containsKey("pipelineSheet") ? "PIPELINE/" : "")
                + context.jobId()
                + "/"
                + context.sourceHash()
                + "/"
                + row.sheetIndex()
                + "/"
                + row.rowNumber()
                + "/"
                + plan.binding()
                + "/"
                + plan.rowHash();
    }

    @Override
    public List<UUID> masterReview(List<ImportRow> rows, ImportContext context, boolean submit) {
        var sheet = sheet(context);
        var lines = new ArrayList<EquipmentMasterReviews.Line>();
        for (var row : rows) {
            var plan = resolver.plan(row, context, sheet);
            String source = origin(row, context, plan);
            if (plan.create() != null) creation.process(plan.create(), source, lines);
            if (plan.update() != null)
                changes.process(plan.equipment().id(), plan.update(), source, lines);
        }
        if (!submit) {
            lines.forEach(line -> reviews.verify(line, false));
            return List.of();
        }
        if (lines.isEmpty()) return List.of();
        if (sheet.initial()) return List.of(reviews.submit(lines));
        return lines.stream().map(line -> reviews.submit(List.of(line))).toList();
    }

    @Override
    public UpsertResult upsert(ImportRow row, ImportContext context) {
        return prepareWrite(row, context).write().get();
    }

    @Override
    public PreparedWrite prepareWrite(ImportRow row, ImportContext context) {
        if (!context.confirming()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw bad();
        var sheet = sheet(context);
        try {
            var plan = resolver.plan(row, context, sheet);
            return new PreparedWrite(
                    new RowResult(List.of(), plan.action(), plan.binding()),
                    () -> write(row, context, sheet, plan));
        } catch (Invalid e) {
            return new PreparedWrite(
                    new RowResult(e.errors),
                    () -> {
                        throw bad();
                    });
        }
    }

    UpsertResult write(
            ImportRow row, ImportContext context, Sheet sheet, EquipmentImportResolver.Plan plan) {
        UUID id;
        String code;
        int version;
        if (plan.create() != null) {
            var created = creation.process(plan.create(), origin(row, context, plan), null);
            id = created.equipmentId();
            code = created.equipCode();
            version = created.version();
        } else {
            id = plan.equipment().id();
            code = plan.equipment().equipCode();
            version =
                    plan.update() == null
                            ? plan.equipment().version()
                            : changes.process(id, plan.update(), origin(row, context, plan), null)
                                    .version();
        }
        resolver.record(row, context, sheet, plan, id, code, version);
        return new UpsertResult(
                id,
                plan.create() != null,
                Map.of(
                        "equipCode",
                        code,
                        "tagNo",
                        plan.location().tagNo(),
                        "version",
                        version,
                        "action",
                        plan.action(),
                        "batchCode",
                        Objects.toString(sheet.batch(), ""),
                        "sheetName",
                        row.sheetName()),
                "REPLAYED".equals(plan.action()));
    }

    private static BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }
}

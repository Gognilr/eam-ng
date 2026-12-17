package com.plant.eam.asset.app;

import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.attr.api.AttrTemplateApi;
import com.plant.eam.attr.api.TemplateVersionRef;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** B01 §10 / Q-593：特种设备登记必须先绑定原实物、原安装及独立的登记版本。 */
@Component
final class SpecialRegistrationImportDef implements ImportDef {
    // B01 设备台账：T09 核对的种类编码受 asset.equipment.se_kind_code 的 varchar(32) 限制。
    private static final int MAX_KIND_CODE_LENGTH = 32;

    static final List<String> PERMISSIONS =
            List.of("asset:equipment:edit", "asset:equipment:view", "asset:location:view");
    private final AttrTemplateApi templates;
    private final SpecialRegistrationImportRows records;

    SpecialRegistrationImportDef(AttrTemplateApi templates, SpecialRegistrationImportRows records) {
        this.templates = templates;
        this.records = records;
    }

    record Sheet(String kind, String batch, TemplateVersionRef template, String marker) {
        boolean initial() {
            return batch != null;
        }
    }

    @Override
    public String code() {
        return "T09_SPECIAL_REGISTRATION";
    }

    @Override
    public String name() {
        return "特种设备登记";
    }

    @Override
    public List<String> requiredPermissions() {
        return PERMISSIONS;
    }

    @Override
    public List<String> uniqueKey() {
        return List.of("equipCode");
    }

    @Override
    public List<String> dependsOn() {
        return List.of("T07_EQUIPMENT");
    }

    @Override
    public List<ImportParam> params() {
        return List.of(
                new ImportParam(
                        "kindCode",
                        "特种设备种类",
                        ImportValueType.CODE,
                        true,
                        "SE_CATALOG",
                        "与原设备登记的种类相同，不通过此表改种类"),
                new ImportParam(
                        "mode",
                        "导入方式",
                        ImportValueType.CODE,
                        true,
                        null,
                        "INITIAL 同批首次建库；UPDATE 按永久设备编码维护"),
                new ImportParam(
                        "batchCode",
                        "T07 建库批次",
                        ImportValueType.TEXT,
                        false,
                        null,
                        "INITIAL 必填本人 T07 原批次；UPDATE 不填写"));
    }

    private Sheet sheet(Map<String, Object> params) {
        if (!(params.get("kindCode") instanceof String kind)
                || kind.isBlank()
                || !kind.equals(kind.strip())
                || kind.length() > MAX_KIND_CODE_LENGTH
                || !(params.get("mode") instanceof String mode)
                || !Set.of("INITIAL", "UPDATE").contains(mode)) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
        if (params.get("batchCode") != null && !(params.get("batchCode") instanceof String))
            throw new BizException(CommonErrors.BAD_REQUEST);
        String batch = (String) params.get("batchCode");
        boolean initial = "INITIAL".equals(mode);
        if (initial
                ? (batch == null || !batch.matches("[A-Za-z0-9_.\\p{IsHan}-]{1,64}"))
                : (batch != null && !batch.isBlank()))
            throw new BizException(CommonErrors.BAD_REQUEST);
        boolean configured = templates.hasApplicableBinding("SE_REG", kind);
        var template = templates.templateFor("SE_REG", kind).orElse(null);
        if ((configured && template == null)
                || (template != null
                        && (!configured
                                || template.versionId() == null
                                || !"SE_REG".equals(template.targetKind())
                                || (template.targetRef() != null
                                        && !template.targetRef().equals(kind))
                                || template.definition() == null
                                || !template.definition().path("fields").isArray())))
            throw new BizException(AssetErrors.SPECIAL_REGISTRATION_TEMPLATE_UNAVAILABLE);
        String marker =
                "template_"
                        + ImportFingerprint.of(
                                code(),
                                mode,
                                kind,
                                initial ? batch : null,
                                template == null ? null : template.versionId().toString());
        return new Sheet(kind, initial ? batch : null, template, marker);
    }

    @Override
    public List<ImportColumn> columns(Map<String, Object> params) {
        var sheet = sheet(params);
        var columns =
                new ArrayList<>(
                        List.of(
                                column(
                                        "tagNo",
                                        "核对位号",
                                        ImportValueType.CODE,
                                        true,
                                        "只核对当前安装，不按现装设备换绑"),
                                column(
                                        "equipCode",
                                        "永久设备编码",
                                        ImportValueType.CODE,
                                        !sheet.initial(),
                                        sheet.initial() ? "同批首建留空，系统查原 T07 成功回执" : "填写本次维护的实物编码"),
                                column(
                                        "equipmentVersion",
                                        "设备版本",
                                        ImportValueType.INTEGER,
                                        !sheet.initial(),
                                        sheet.initial() ? "同批首建留空，使用原 T07 回执" : "填写当前设备版本"),
                                column(
                                        "operation",
                                        "登记操作",
                                        ImportValueType.CODE,
                                        true,
                                        sheet.initial()
                                                ? "填写 CREATE；已有登记请用按编码维护模板"
                                                : "新增填 CREATE；修改填 UPDATE"),
                                column(
                                        "registrationVersion",
                                        "登记版本",
                                        ImportValueType.INTEGER,
                                        false,
                                        "CREATE 留空且登记必须不存在；UPDATE 必填当前登记版本，不能用设备版本代替"),
                                column(
                                        "seCatalogCode",
                                        "特种设备目录末级编码",
                                        ImportValueType.CODE,
                                        false,
                                        "仅核对设备品种，不通过登记改设备分类"),
                                column("regCertNo", "使用登记证号", ImportValueType.TEXT, false, null),
                                column("registerCode", "注册代码", ImportValueType.TEXT, false, null),
                                column(
                                        "deviceCode",
                                        "设备代码",
                                        ImportValueType.TEXT,
                                        false,
                                        "不是台账永久设备编码"),
                                column("internalNo", "单位内部编号", ImportValueType.TEXT, false, null),
                                column("inspectionOrg", "检验机构", ImportValueType.TEXT, false, null),
                                column(
                                        "lastInspectionDate",
                                        "上次检验日期",
                                        ImportValueType.DATE,
                                        false,
                                        "YYYY-MM-DD"),
                                column(
                                        "inspectionConclusion",
                                        "检验结论",
                                        ImportValueType.TEXT,
                                        false,
                                        null),
                                column(
                                        "inspectionCycleMonths",
                                        "检验周期（月）",
                                        ImportValueType.INTEGER,
                                        false,
                                        "正整数"),
                                column(
                                        "nextInspectionDate",
                                        "下次检验日期",
                                        ImportValueType.DATE,
                                        false,
                                        "手工模式填写；自动模式以系统计算为准"),
                                column(
                                        "nextDateManual",
                                        "手工调整下次检验日期",
                                        ImportValueType.BOOLEAN,
                                        false,
                                        "新增默认否，修改留空保留原模式"),
                                column("safetyGrade", "安全状况等级", ImportValueType.TEXT, false, null),
                                column(
                                        "certificateFileName",
                                        "使用登记证附件",
                                        ImportValueType.TEXT,
                                        false,
                                        "本次不支持绑定，须留空；请在原登记页归档"),
                                column(
                                        "inspectionReportFileName",
                                        "检验报告附件",
                                        ImportValueType.TEXT,
                                        false,
                                        "本次不支持绑定，须留空；请在原登记页归档")));
        if (sheet.template() != null) {
            columns.addAll(EquipmentImportTemplate.columns(sheet.template(), false));
            for (var field : sheet.template().definition().path("fields")) {
                if ("FILE".equals(field.path("type").asText())
                        && field.path("importable").asBoolean(false))
                    columns.add(
                            column(
                                    "attr." + field.path("code").asText(),
                                    field.path("name").asText(),
                                    ImportValueType.TEXT,
                                    false,
                                    "没有批准的导入绑定，请留空"));
            }
        }
        columns.add(column(sheet.marker(), "模板校验", ImportValueType.TEXT, false, "保留本列并留空"));
        return List.copyOf(columns);
    }

    private ImportColumn column(
            String key, String name, ImportValueType type, boolean required, String help) {
        return new ImportColumn(
                key, name, type, required, null, null, help == null ? "修改时空白保留原值" : help);
    }

    @Override
    public Map<String, Object> prepareReferences(List<ImportRow> rows, ImportContext context) {
        return Map.of("t09Sheet", sheet(context.params()));
    }

    @Override
    public List<String> duplicateKeys(ImportRow row, ImportContext context) {
        var match = new ArrayList<String>();
        String tag = cell(row, "tagNo"), device = cell(row, "equipCode");
        if (tag != null) match.add("tag:" + tag);
        if (device != null) match.add("device:" + device);
        return List.copyOf(match);
    }

    @Override
    public RowResult validate(ImportRow row, ImportContext context) {
        try {
            return checked(records.plan(row, context, resolve(context)));
        } catch (Invalid e) {
            return new RowResult(e.errors);
        }
    }

    @Override
    public PreparedWrite prepareWrite(ImportRow row, ImportContext context) {
        if (!context.confirming()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw new BizException(CommonErrors.ACCESS_DENIED);
        try {
            var plan = records.plan(row, context, resolve(context));
            return new PreparedWrite(checked(plan), () -> records.write(row, context, plan));
        } catch (Invalid e) {
            return new PreparedWrite(
                    new RowResult(e.errors),
                    () -> {
                        throw new BizException(CommonErrors.VALIDATION_FAILED);
                    });
        }
    }

    @Override
    public UpsertResult upsert(ImportRow row, ImportContext context) {
        return prepareWrite(row, context).write().get();
    }

    private static Sheet resolve(ImportContext context) {
        if (context.jobId() == null
                || context.sourceHash() == null
                || !(context.references().get("t09Sheet") instanceof Sheet sheet))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return sheet;
    }

    private static RowResult checked(SpecialRegistrationImportRows.Plan plan) {
        return new RowResult(List.of(), plan.action(), plan.binding());
    }

    static String cell(ImportRow row, String key) {
        Object raw = row.values().get(key);
        return raw == null || raw.toString().isBlank() ? null : raw.toString();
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
}

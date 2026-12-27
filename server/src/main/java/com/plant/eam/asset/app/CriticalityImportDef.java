package com.plant.eam.asset.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** B01 §10、Q-593：模板绑定建库方式和批次，评估一律追加。 */
@Component
final class CriticalityImportDef implements ImportDef, ImportIssueReview {
    static final List<String> PERMISSIONS =
            List.of(
                    "asset:criticality:edit",
                    "asset:equipment:view",
                    "asset:location:view",
                    "sys:person:view");
    private final CriticalityImportRows rows;

    CriticalityImportDef(CriticalityImportRows rows) {
        this.rows = rows;
    }

    @Override
    public String code() {
        return "T12_CRITICALITY";
    }

    @Override
    public String name() {
        return "设备关键性评估";
    }

    @Override
    public List<String> requiredPermissions() {
        return PERMISSIONS;
    }

    @Override
    public List<String> dependsOn() {
        return List.of("T07_EQUIPMENT");
    }

    @Override
    public List<String> uniqueKey() {
        return List.of("equipCode", "assessmentDate");
    }

    @Override
    public List<ImportParam> params() {
        return List.of(
                new ImportParam(
                        "mode",
                        "导入方式",
                        ImportValueType.CODE,
                        true,
                        null,
                        "INITIAL 同批首次建库，UPDATE 按永久设备编码追加"),
                new ImportParam(
                        "batchCode",
                        "T07 建库批次",
                        ImportValueType.TEXT,
                        false,
                        null,
                        "INITIAL 填本人原 T07 批次，UPDATE 留空"));
    }

    private record Sheet(String batch, String marker) {}

    private Sheet sheet(Map<String, Object> params) {
        var mode = params.get("mode");
        var batch = params.get("batchCode");
        if ("INITIAL".equals(mode)
                && batch instanceof String b
                && b.matches("[A-Za-z0-9_.\\p{IsHan}-]{1,64}"))
            return new Sheet(b, "template_" + ImportFingerprint.of(code(), "INITIAL", b));
        if ("UPDATE".equals(mode) && (batch == null || batch instanceof String b && b.isBlank()))
            return new Sheet(null, "template_" + ImportFingerprint.of(code(), "UPDATE"));
        throw new BizException(CommonErrors.BAD_REQUEST);
    }

    @Override
    public List<ImportColumn> columns(Map<String, Object> params) {
        var sheet = sheet(params);
        boolean update = sheet.batch() == null;
        return List.of(
                new ImportColumn(
                        "tagNo", "核对位号", ImportValueType.CODE, true, null, null, "只认原实物及原安装"),
                new ImportColumn(
                        "equipCode",
                        "永久设备编码",
                        ImportValueType.CODE,
                        update,
                        null,
                        null,
                        update ? "必填永久编码" : "留空，按本人同批 T07 成功回执定位"),
                new ImportColumn(
                        "equipmentVersion",
                        "设备版本",
                        ImportValueType.INTEGER,
                        update,
                        null,
                        null,
                        update ? "填写当前设备版本" : "留空，核对原 T07 写后版本"),
                score("sScore", "安全影响 S"),
                score("eScore", "环保影响 E"),
                score("pScore", "生产影响 P"),
                score("mScore", "维修难度与成本 M"),
                score("fScore", "故障频率 F"),
                new ImportColumn(
                        "assessorEmpNo",
                        "评估人工号",
                        ImportValueType.CODE,
                        true,
                        null,
                        null,
                        "按文本填写，保留前导零"),
                new ImportColumn(
                        "assessmentDate",
                        "评估日期",
                        ImportValueType.DATE,
                        true,
                        null,
                        null,
                        "YYYY-MM-DD，上海自然日，每台每天一份，只追加较新评估"),
                new ImportColumn(
                        sheet.marker(),
                        "模板校验",
                        ImportValueType.TEXT,
                        false,
                        null,
                        null,
                        "保留本列并留空"));
    }

    private ImportColumn score(String key, String name) {
        return new ImportColumn(
                key, name, ImportValueType.INTEGER, true, null, null, "填写当前评估模型允许的整数分值，等级由系统计算");
    }

    @Override
    public List<String> duplicateKeys(ImportRow row, ImportContext context) {
        var code = cell(row, "equipCode");
        var tag = cell(row, "tagNo");
        var keys = new ArrayList<String>();
        // 同一实物的多次写入不能共用同一个预览父版本。
        if (code != null) keys.add("device:" + code);
        if (tag != null) keys.add("tag:" + tag);
        return keys;
    }

    static final class Invalid extends RuntimeException {
        final String key;

        Invalid(String key, String message) {
            super(message);
            this.key = key;
        }

        RowResult result() {
            return new RowResult(List.of(new ImportFieldError(key, getMessage())));
        }
    }

    record Input(
            String batch,
            String code,
            Integer expected,
            String tag,
            String employee,
            LocalDate date,
            String hash) {}

    static String cell(ImportRow row, String key) {
        Object value = row.values().get(key);
        return value == null || value.toString().isBlank() ? null : value.toString();
    }

    private Input input(ImportRow row, ImportContext context) {
        var sheet = sheet(context.params());
        if (!row.values().containsKey(sheet.marker()) || !context.fileIds(row).isEmpty())
            throw new Invalid(null, "请使用原方式和批次的评估模板，不支持附件");
        var tag = cell(row, "tagNo");
        if (tag == null || !tag.matches("[A-Z0-9-]{1,50}"))
            throw new Invalid("tagNo", "请填写规范的核对位号");
        String code = cell(row, "equipCode"), version = cell(row, "equipmentVersion");
        Integer expected = null;
        if (sheet.batch() != null) {
            if (code != null || version != null)
                throw new Invalid(
                        code != null ? "equipCode" : "equipmentVersion", "同批首建用原 T07 回执，编码与版本留空");
        } else {
            if (code == null || !code.matches("EQ[0-9]{7}"))
                throw new Invalid("equipCode", "请填写永久设备编码，不能按位号更新");
            try {
                if (version == null || !version.matches("[0-9]{1,10}"))
                    throw new NumberFormatException();
                expected = Integer.valueOf(version);
            } catch (NumberFormatException ex) {
                throw new Invalid("equipmentVersion", "请填写设备当前版本");
            }
        }
        var raw = cell(row, "assessmentDate");
        LocalDate date;
        try {
            if (raw == null || !raw.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))
                throw new Invalid("assessmentDate", "请按 YYYY-MM-DD 填写评估日期");
            date = LocalDate.parse(raw);
            if (date.getYear() < 1) throw new Invalid("assessmentDate", "请核对评估日期");
        } catch (DateTimeException ex) {
            throw new Invalid("assessmentDate", "评估日期无效");
        }
        String employee = cell(row, "assessorEmpNo");
        String hash =
                ImportFingerprint.of(
                        sheet.marker(),
                        code,
                        version,
                        tag,
                        employee,
                        raw,
                        cell(row, "sScore"),
                        cell(row, "eScore"),
                        cell(row, "pScore"),
                        cell(row, "mScore"),
                        cell(row, "fScore"));
        return new Input(sheet.batch(), code, expected, tag, employee, date, hash);
    }

    @Override
    public RowResult validate(ImportRow row, ImportContext context) {
        try {
            return rows.plan(row, context, input(row, context)).checked();
        } catch (Invalid ex) {
            return ex.result();
        }
    }

    @Override
    public PreparedWrite prepareWrite(ImportRow row, ImportContext context) {
        if (!context.confirming()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw new BizException(CommonErrors.ACCESS_DENIED);
        try {
            var plan = rows.plan(row, context, input(row, context));
            return new PreparedWrite(plan.checked(), () -> rows.write(row, context, plan));
        } catch (Invalid ex) {
            return new PreparedWrite(
                    ex.result(),
                    () -> {
                        throw new BizException(CommonErrors.VALIDATION_FAILED);
                    });
        }
    }

    @Override
    public UpsertResult upsert(ImportRow row, ImportContext context) {
        return prepareWrite(row, context).write().get();
    }

    @Override
    public Review review(UUID actor, UUID job, String sourceHash) {
        return new Review(rows.readable(actor, job, sourceHash), Map.of());
    }

    @Override
    public ImportRow issueSource(ImportRow row, Map<String, Object> params) {
        String employee = cell(row, "assessorEmpNo");
        return new ImportRow(
                row.sheetIndex(),
                row.sheetName(),
                row.rowNumber(),
                employee == null ? Map.of() : Map.of("assessorEmpNo", employee));
    }

    @Override
    public Review reviewIssues(UUID actor, List<ImportRow> sources) {
        for (var source : sources) {
            var employee = cell(source, "assessorEmpNo");
            if (employee != null && !rows.visible(actor, employee))
                return new Review(false, Map.of());
        }
        return new Review(true, Map.of());
    }
}

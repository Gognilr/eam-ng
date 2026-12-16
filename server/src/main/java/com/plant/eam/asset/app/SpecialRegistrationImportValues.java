package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.SpecialRegistrationImportDef.cell;

import com.plant.eam.asset.api.SpecialRegistrationRef;
import com.plant.eam.asset.app.SpecialRegistrationImportDef.Invalid;
import com.plant.eam.asset.app.SpecialRegistrationImportDef.Sheet;
import com.plant.eam.asset.domain.SpecialRegistrationDates;
import com.plant.eam.attr.api.AttrTemplateApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.*;

@Component
final class SpecialRegistrationImportValues {
    private final AttrTemplateApi templates;

    SpecialRegistrationImportValues(AttrTemplateApi templates) {
        this.templates = templates;
    }

    static void rejectFiles(ImportRow row, ImportContext context, Sheet sheet) {
        var errors = new ArrayList<ImportFieldError>();
        for (String key : List.of("certificateFileName", "inspectionReportFileName"))
            if (cell(row, key) != null)
                errors.add(new ImportFieldError(key, "此附件未配置导入绑定，请留空并按现有登记流程归档"));
        if (sheet.template() != null) {
            for (var field : sheet.template().definition().path("fields")) {
                String key = "attr." + field.path("code").asText();
                if ("FILE".equals(field.path("type").asText()) && cell(row, key) != null)
                    errors.add(new ImportFieldError(key, "此文件字段须经原登记入口绑定，请留空"));
            }
        }
        if (!context.fileIds(row).isEmpty())
            errors.add(new ImportFieldError(null, "此登记没有启用 Excel 附件绑定，不能写入"));
        if (!errors.isEmpty()) throw new Invalid(errors);
    }

    SpecialRegistrationSaveService.Command command(
            ImportRow row, Sheet sheet, SpecialRegistrationRef previous, int equipmentVersion) {
        String cert = text(row, "regCertNo", 60, previous == null ? null : previous.regCertNo());
        String register =
                text(row, "registerCode", 60, previous == null ? null : previous.registerCode());
        String device =
                text(row, "deviceCode", 60, previous == null ? null : previous.deviceCode());
        String internal =
                text(row, "internalNo", 60, previous == null ? null : previous.internalNo());
        String org =
                text(row, "inspectionOrg", 200, previous == null ? null : previous.inspectionOrg());
        String conclusion =
                text(
                        row,
                        "inspectionConclusion",
                        100,
                        previous == null ? null : previous.inspectionConclusion());
        String grade =
                text(row, "safetyGrade", 10, previous == null ? null : previous.safetyGrade());
        LocalDate last = date(row, "lastInspectionDate");
        if (last == null && previous != null) last = previous.lastInspectionDate();
        Integer cycle = number(row, "inspectionCycleMonths");
        if (cycle == null && previous != null) cycle = previous.inspectionCycleMonths();
        if (cycle != null && cycle <= 0) throw new Invalid("inspectionCycleMonths", "检验周期必须是正整数月");
        boolean manual = manual(row, previous != null && previous.nextDateManual());
        LocalDate submitted = date(row, "nextInspectionDate");
        if (manual && submitted == null && previous != null && previous.nextDateManual())
            submitted = previous.nextInspectionDate();
        try {
            SpecialRegistrationDates.resolve(last, cycle, manual, submitted);
        } catch (BizException e) {
            throw new Invalid(
                    "nextInspectionDate",
                    manual ? "手工模式必须明确给出有效的下次检验日期" : "自动模式的下次日期由上次日期和周期计算，请留空或填写一致日期");
        }
        UUID template = sheet.template() == null ? null : sheet.template().versionId();
        if (previous != null && !Objects.equals(previous.attrVersionId(), template))
            throw new Invalid(null, "原登记的属性模板版本不同，请先在登记页核对历史属性，不经 Excel 隐式迁移");
        JsonNode attrs = attrs(row, sheet, previous);
        return new SpecialRegistrationSaveService.Command(
                equipmentVersion,
                template,
                cert,
                register,
                device,
                internal,
                org,
                last,
                conclusion,
                cycle,
                submitted,
                manual,
                grade,
                attrs);
    }

    private JsonNode attrs(ImportRow row, Sheet sheet, SpecialRegistrationRef previous) {
        JsonNode old = previous == null ? null : previous.attrs();
        var template = sheet.template();
        if (template == null) {
            if (old != null && (!old.isObject() || !old.isEmpty()))
                throw new Invalid(null, "无当前登记模板，不能覆盖原有属性");
            return old;
        }
        if (old != null && !old.isObject()) throw new Invalid(null, "历史登记属性格式不匹配，请在原登记页核对");
        ObjectNode result =
                old instanceof ObjectNode obj ? obj : JsonNodeFactory.instance.objectNode();
        var errors = new ArrayList<ImportFieldError>();
        for (var field : template.definition().path("fields")) {
            String type = field.path("type").asText(), code = field.path("code").asText();
            if (type.startsWith("REF_")
                    && row.values().keySet().stream()
                            .anyMatch(
                                    key ->
                                            (key.equals("attr." + code)
                                                            || key.startsWith("attr." + code + "."))
                                                    && cell(row, key) != null))
                errors.add(new ImportFieldError("attr." + code, "本次不批量改写动态引用，留空保留原值并在登记页维护"));
        }
        if (!errors.isEmpty()) throw new Invalid(errors);
        EquipmentImportTemplate.apply(template, row, result, errors);
        if (!errors.isEmpty()) throw new Invalid(errors);
        // 规格：Q-569，预校验完整字段；写入沿用原服务核真实模板、REF、FILE。
        var validation =
                templates.validateScope(template.versionId(), "FIELD", null, result, false);
        if (validation == null || validation.valid() != validation.errors().isEmpty())
            throw new Invalid(null, "无法验证当前特种设备登记模板");
        if (!validation.valid())
            throw new Invalid(
                    validation.errors().stream()
                            .map(
                                    e ->
                                            new ImportFieldError(
                                                    e.fieldPath() == null || e.fieldPath().isBlank()
                                                            ? null
                                                            : "attr." + e.fieldPath(),
                                                    e.message()))
                            .toList());
        return result;
    }

    // hardcode-ok: B01 第9节、Q-573 与既有保存服务的固定字段容量。
    private static String text(ImportRow row, String key, int max, String old) {
        String input = cell(row, key);
        if (input == null) return old;
        String result = input.strip();
        if (result.length() > max) throw new Invalid(key, "长度超过允许上限 " + max);
        return result;
    }

    static Integer number(ImportRow row, String key) {
        String input = cell(row, key);
        if (input == null) return null;
        if (input.matches("[0-9]{1,10}")) {
            try {
                return Integer.valueOf(input);
            } catch (NumberFormatException ignored) {
                // 超出非负整型列的存储范围。
            }
        }
        throw new Invalid(key, "请填写有效的非负整数");
    }

    private static LocalDate date(ImportRow row, String key) {
        String input = cell(row, key);
        if (input == null) return null;
        if (input.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            try {
                LocalDate result = LocalDate.parse(input);
                if (result.getYear() > 0) return result;
            } catch (DateTimeParseException ignored) {
                // 无效日历日期按行报告。
            }
        }
        throw new Invalid(key, "请填写正确日期（YYYY-MM-DD）");
    }

    private static boolean manual(ImportRow row, boolean old) {
        String input = cell(row, "nextDateManual");
        if (input == null) return old;
        try {
            return EquipmentImportTemplate.parseBoolean(input.strip());
        } catch (IllegalArgumentException e) {
            throw new Invalid("nextDateManual", "请选择是或否");
        }
    }
}

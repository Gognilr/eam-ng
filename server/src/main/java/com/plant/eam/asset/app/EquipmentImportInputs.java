package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.EquipmentImportDef.value;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.EquipmentImportDef.Invalid;
import com.plant.eam.asset.app.EquipmentImportDef.Sheet;
import com.plant.eam.attr.api.AttrTemplateApi;
import com.plant.eam.common.imports.*;
import com.plant.eam.config.api.*;
import jakarta.validation.Validator;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** 只把明确填写的可维护字段传给现有设备命令；更新空白不清空，状态列仅作核对。 */
@Component
final class EquipmentImportInputs {
    private final ObjectMapper mapper;
    private final Validator validator;
    private final AttrTemplateApi templates;
    private final DictionaryApi dictionary;

    EquipmentImportInputs(
            ObjectMapper mapper,
            Validator validator,
            AttrTemplateApi templates,
            DictionaryApi dictionary) {
        this.mapper = mapper;
        this.validator = validator;
        this.templates = templates;
        this.dictionary = dictionary;
    }

    record Command(EquipmentCreateRequest create, EquipmentUpdateRequest update, String serial) {}

    static String normalizedText(ImportRow row, String key) {
        var text = value(row, key);
        return text == null ? null : text.strip();
    }

    Command build(
            ImportRow row,
            Sheet sheet,
            LocationRef location,
            EquipmentFacts existing,
            UUID maker,
            UUID model) {
        var data = mapper.createObjectNode();
        var errors = new ArrayList<ImportFieldError>();
        for (String key :
                List.of(
                        "name",
                        "serialNo",
                        "seKindCode",
                        "seCatalogCode",
                        "assetCategoryCode",
                        "finAssetNo",
                        "remark")) {
            var text = normalizedText(row, key);
            if (text != null) data.put(key, text);
        }
        for (String key : List.of("manufactureDate", "commissionDate")) {
            var text = value(row, key);
            if (text == null) continue;
            try {
                data.put(key, LocalDate.parse(text).toString());
            } catch (DateTimeParseException e) {
                errors.add(new ImportFieldError(key, "日期请按 YYYY-MM-DD 填写"));
            }
        }
        if (maker != null) {
            data.put("manufacturerId", maker.toString());
            data.put("modelId", model.toString());
        }
        var special = value(row, "specialEquipment");
        if (special != null) {
            try {
                data.put("specialEquipment", EquipmentImportTemplate.parseBoolean(special.strip()));
            } catch (IllegalArgumentException e) {
                errors.add(new ImportFieldError("specialEquipment", "请填写是或否"));
            }
        }
        if (!enabled("ASSET_CATEGORY", value(row, "assetCategoryCode")))
            errors.add(new ImportFieldError("assetCategoryCode", "请核对资产分类字典"));
        String kind = value(row, "seKindCode"), catalog = value(row, "seCatalogCode");
        if (sheet.initial() && data.path("specialEquipment").asBoolean(false) && kind == null)
            errors.add(new ImportFieldError("seKindCode", "特种设备必须填写种类"));
        if (kind != null
                && dictionary
                        .item("SE_CATALOG", kind)
                        .filter(x -> x.enabled() && x.parentCode() == null)
                        .isEmpty())
            errors.add(new ImportFieldError("seKindCode", "特种设备种类必须是启用的目录根项"));
        if (!enabled("SE_CATALOG", catalog))
            errors.add(new ImportFieldError("seCatalogCode", "请核对特种设备品种字典"));

        ObjectNode attrs =
                existing != null && existing.attr() instanceof ObjectNode stored
                        ? stored
                        : mapper.createObjectNode();
        boolean changed = EquipmentImportTemplate.apply(sheet.template(), row, attrs, errors);
        if (changed || existing == null) {
            if (existing != null && !sheet.template().versionId().equals(existing.attrVersionId()))
                errors.add(new ImportFieldError("version", "设备参数模板与当前模板不一致，请先核对迁移"));
            var checked = templates.validate(sheet.template().versionId(), attrs, false);
            for (var e : checked.errors())
                errors.add(new ImportFieldError("attr." + e.fieldPath(), e.message()));
            data.set("attrs", attrs);
            data.put("attrVersionId", sheet.template().versionId().toString());
        }
        if (existing == null) {
            data.put("locationId", location.id().toString());
            data.put("classId", sheet.classification().id().toString());
            data.put("useStatus", value(row, "useStatus"));
            data.put("techStatus", value(row, "techStatus"));
        } else {
            if (value(row, "useStatus") != null
                    && !existing.useStatus().equals(value(row, "useStatus")))
                errors.add(new ImportFieldError("useStatus", "普通导入不得修改使用状态"));
            if (value(row, "techStatus") != null
                    && !existing.techStatus().equals(value(row, "techStatus")))
                errors.add(new ImportFieldError("techStatus", "普通导入不得修改技术状况"));
            if (data.isEmpty())
                errors.add(new ImportFieldError("equipCode", "请填写需要维护的字段，空白默认保留原值"));
            data.put("version", existing.version());
        }
        if (!errors.isEmpty()) throw new Invalid(errors);
        String serial = data.has("serialNo") ? data.get("serialNo").asText() : null;
        if (existing == null)
            return new Command(command(data, EquipmentCreateRequest.class), null, serial);
        return new Command(null, command(data, EquipmentUpdateRequest.class), serial);
    }

    private boolean enabled(String type, String code) {
        return code == null
                || dictionary.item(type, code).filter(DictionaryItemView::enabled).isPresent();
    }

    private <T> T command(ObjectNode data, Class<T> type) {
        T command;
        try {
            command = mapper.treeToValue(data, type);
        } catch (tools.jackson.core.JacksonException | IllegalArgumentException invalid) {
            throw new Invalid(null, "请核对设备字段格式和必填项");
        }
        var violations = validator.validate(command);
        if (!violations.isEmpty())
            throw new Invalid(
                    violations.stream()
                            .map(
                                    v ->
                                            new ImportFieldError(
                                                    v.getPropertyPath().toString(),
                                                    "请检查必填、格式、长度或状态取值"))
                            .toList());
        return command;
    }
}

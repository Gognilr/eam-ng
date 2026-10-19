package com.plant.eam.config.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.FormDef;
import com.plant.eam.config.api.FormFieldConfig;
import com.plant.eam.config.domain.ConfigErrors;
import com.plant.eam.config.spi.ConfigApplyMode;
import com.plant.eam.config.spi.ConfigItem;
import com.plant.eam.config.spi.ExportScope;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
class FormConfigContributor extends AbstractConfigContributor {

    private final FormRuleService formRuleService;

    FormConfigContributor(ObjectMapper objectMapper, FormRuleService formRuleService) {
        super(objectMapper);
        this.formRuleService = formRuleService;
    }

    @Override
    public String section() {
        return "form";
    }

    @Override
    public List<ConfigItem> export(ExportScope scope) {
        List<ConfigItem> result = new ArrayList<>();
        for (FormDef definition : formRuleService.forms()) {
            if (!scope.includes(definition.code())) {
                continue;
            }
            List<Map<String, Object>> fields =
                    formRuleService.fields(definition.code()).stream()
                            .map(FormConfigContributor::exportField)
                            .toList();
            result.add(item(definition.code(), definition.code(), Map.of("fields", fields)));
        }
        return List.copyOf(result);
    }

    @Override
    public com.plant.eam.config.spi.ConfigDiffResult diff(List<ConfigItem> incoming) {
        Map<String, ConfigItem> current = new LinkedHashMap<>();
        for (ConfigItem item : export(new ExportScope(java.util.Set.of()))) {
            current.put(item.code(), item);
        }
        return compare(incoming, current::get);
    }

    @Override
    public void apply(List<ConfigItem> items, ConfigApplyMode mode) {
        if (mode != ConfigApplyMode.ADD_AND_UPDATE) {
            throw new BizException(ConfigErrors.CONFIG_PACKAGE_INVALID, "不支持的表单配置应用模式");
        }
        for (ConfigItem item : items) {
            FormContent content = decode(item);
            Map<String, FormFieldConfig> current = new LinkedHashMap<>();
            for (FormFieldConfig field : formRuleService.fields(item.code())) {
                current.put(field.fieldKey(), field);
            }
            List<FormFieldConfig> updates =
                    content.fields().stream()
                            .map(
                                    field -> {
                                        FormFieldConfig old = current.get(field.fieldKey());
                                        if (old == null) {
                                            throw new BizException(
                                                    ConfigErrors.CONFIGURATION_INVALID,
                                                    "配置包包含未声明的表单字段");
                                        }
                                        return new FormFieldConfig(
                                                field.fieldKey(),
                                                field.label(),
                                                field.visibleWeb(),
                                                field.visibleMobile(),
                                                field.requiredWeb(),
                                                field.requiredMobile(),
                                                field.defaultSource(),
                                                field.helpText(),
                                                field.sort(),
                                                old.version());
                                    })
                            .toList();
            formRuleService.updateFields(item.code(), updates);
        }
    }

    private FormContent decode(ConfigItem item) {
        try {
            FormContent content =
                    objectMapper.readValue(
                            objectMapper.writeValueAsBytes(item.content()), FormContent.class);
            if (content.fields() == null) {
                throw new BizException(ConfigErrors.CONFIG_PACKAGE_INVALID, "表单字段配置缺失");
            }
            return content;
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BizException(ConfigErrors.CONFIG_PACKAGE_INVALID, "表单配置内容格式无效");
        }
    }

    private static Map<String, Object> exportField(FormFieldConfig field) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("fieldKey", field.fieldKey());
        value.put("label", field.label());
        value.put("visibleWeb", field.visibleWeb());
        value.put("visibleMobile", field.visibleMobile());
        value.put("requiredWeb", field.requiredWeb());
        value.put("requiredMobile", field.requiredMobile());
        value.put("defaultSource", field.defaultSource());
        value.put("helpText", field.helpText());
        value.put("sort", field.sort());
        return value;
    }

    private record FormContent(List<FormFieldConfig> fields) {}
}

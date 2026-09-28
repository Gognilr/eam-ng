package com.plant.eam.config.app;

import com.plant.eam.config.api.ConfigParameterView;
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
class SystemParameterConfigContributor extends AbstractConfigContributor {

    private final ConfigManagementService configManagementService;

    SystemParameterConfigContributor(
            ObjectMapper objectMapper, ConfigManagementService configManagementService) {
        super(objectMapper);
        this.configManagementService = configManagementService;
    }

    @Override
    public String section() {
        return "system-param";
    }

    @Override
    public List<ConfigItem> export(ExportScope scope) {
        List<ConfigItem> result = new ArrayList<>();
        for (ConfigParameterView value : configManagementService.parameters()) {
            if (value.editable() && scope.includes(value.code())) {
                Map<String, Object> content = new LinkedHashMap<>();
                content.put("value", value.value());
                result.add(item(value.code(), value.name(), content));
            }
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
            throw new IllegalArgumentException("不支持的系统参数配置应用模式");
        }
        for (ConfigItem item : items) {
            ConfigParameterView current = find(item.code());
            if (current == null || !current.editable()) {
                throw new com.plant.eam.common.api.BizException(
                        com.plant.eam.config.domain.ConfigErrors.BUILTIN_CONFIGURATION_IMMUTABLE,
                        item.code());
            }
            Object value = item.content().get("value");
            configManagementService.updateParameter(
                    item.code(), value == null ? null : String.valueOf(value), current.version());
        }
    }

    private ConfigParameterView find(String code) {
        return configManagementService.parameters().stream()
                .filter(value -> value.code().equals(code))
                .findFirst()
                .orElse(null);
    }
}

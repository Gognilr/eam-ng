package com.plant.eam.config.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.FeatureFlagView;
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
class FeatureFlagConfigContributor extends AbstractConfigContributor {

    private final ConfigManagementService configManagementService;

    FeatureFlagConfigContributor(
            ObjectMapper objectMapper, ConfigManagementService configManagementService) {
        super(objectMapper);
        this.configManagementService = configManagementService;
    }

    @Override
    public String section() {
        return "feature-flag";
    }

    @Override
    public List<ConfigItem> export(ExportScope scope) {
        List<ConfigItem> result = new ArrayList<>();
        for (FeatureFlagView value : configManagementService.featureFlags()) {
            if (scope.includes(value.code())) {
                result.add(item(value.code(), value.name(), Map.of("enabled", value.enabled())));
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
            throw new BizException(ConfigErrors.CONFIG_PACKAGE_INVALID, "不支持的功能开关配置应用模式");
        }
        for (ConfigItem item : items) {
            Object enabled = item.content().get("enabled");
            if (!(enabled instanceof Boolean enabledValue)) {
                throw new BizException(ConfigErrors.CONFIG_PACKAGE_INVALID, "功能开关状态无效");
            }
            FeatureFlagView current = find(item.code());
            if (current == null) {
                throw new BizException(ConfigErrors.CONFIGURATION_NOT_FOUND, item.code());
            }
            configManagementService.updateFeatureFlag(item.code(), enabledValue, current.version());
        }
    }

    private FeatureFlagView find(String code) {
        return configManagementService.featureFlags().stream()
                .filter(value -> value.code().equals(code))
                .findFirst()
                .orElse(null);
    }
}

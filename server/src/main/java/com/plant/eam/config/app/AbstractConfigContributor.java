package com.plant.eam.config.app;

import com.plant.eam.config.spi.ConfigChangeType;
import com.plant.eam.config.spi.ConfigContributor;
import com.plant.eam.config.spi.ConfigDiffEntry;
import com.plant.eam.config.spi.ConfigDiffResult;
import com.plant.eam.config.spi.ConfigItem;
import java.util.List;
import java.util.function.Function;
import tools.jackson.databind.ObjectMapper;

abstract class AbstractConfigContributor implements ConfigContributor {

    protected final ObjectMapper objectMapper;

    AbstractConfigContributor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    protected ConfigDiffResult compare(
            List<ConfigItem> incoming, Function<String, ConfigItem> currentByCode) {
        List<ConfigDiffEntry> entries =
                incoming.stream()
                        .map(
                                item -> {
                                    ConfigItem current = currentByCode.apply(item.code());
                                    ConfigChangeType type =
                                            current == null
                                                    ? ConfigChangeType.NEW
                                                    : same(current, item)
                                                            ? ConfigChangeType.SAME
                                                            : ConfigChangeType.MODIFIED;
                                    return new ConfigDiffEntry(item.code(), item.name(), type);
                                })
                        .toList();
        return new ConfigDiffResult(section(), entries);
    }

    protected boolean same(ConfigItem left, ConfigItem right) {
        return java.util.Objects.equals(left.name(), right.name())
                && objectMapper
                        .valueToTree(left.content())
                        .equals(objectMapper.valueToTree(right.content()));
    }

    protected static ConfigItem item(String code, String name, Object content) {
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> values = (java.util.Map<String, Object>) content;
        return new ConfigItem(code, name, values, null);
    }
}

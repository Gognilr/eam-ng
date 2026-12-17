package com.plant.eam.config.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.NumberRuleView;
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
class NumberRuleConfigContributor extends AbstractConfigContributor {

    private final NumberRuleService numberRuleService;

    NumberRuleConfigContributor(ObjectMapper objectMapper, NumberRuleService numberRuleService) {
        super(objectMapper);
        this.numberRuleService = numberRuleService;
    }

    @Override
    public String section() {
        return "number-rule";
    }

    @Override
    public List<ConfigItem> export(ExportScope scope) {
        List<ConfigItem> result = new ArrayList<>();
        for (NumberRuleView value : numberRuleService.rules()) {
            if (scope.includes(value.code())) {
                result.add(
                        item(
                                value.code(),
                                value.name(),
                                Map.of("segments", value.segments(), "enabled", value.enabled())));
            }
        }
        return List.copyOf(result);
    }

    @Override
    public com.plant.eam.config.spi.ConfigDiffResult diff(List<ConfigItem> incoming) {
        incoming.forEach(this::checkedContent);
        Map<String, ConfigItem> current = new LinkedHashMap<>();
        for (ConfigItem item : export(new ExportScope(java.util.Set.of()))) {
            current.put(item.code(), item);
        }
        return compare(incoming, current::get);
    }

    @Override
    public void apply(List<ConfigItem> items, ConfigApplyMode mode) {
        if (mode != ConfigApplyMode.ADD_AND_UPDATE) {
            throw invalid("不支持的编码规则配置应用模式");
        }
        for (ConfigItem item : items) {
            RuleContent content = checkedContent(item);
            NumberRuleView current = find(item.code());
            if (current == null) {
                current = numberRuleService.create(item.code(), item.name(), content.segments());
                if (!content.enabled()) {
                    numberRuleService.update(
                            item.code(), item.name(), content.segments(), false, current.version());
                }
            } else {
                numberRuleService.update(
                        item.code(),
                        item.name(),
                        content.segments(),
                        content.enabled(),
                        current.version());
            }
        }
    }

    private NumberRuleView find(String code) {
        return numberRuleService.rules().stream()
                .filter(value -> value.code().equals(code))
                .findFirst()
                .orElse(null);
    }

    private RuleContent checkedContent(ConfigItem item) {
        if (item.name() == null || item.name().isBlank()) {
            throw invalid("编码规则名称不能为空");
        }
        try {
            RuleContent content =
                    objectMapper.readValue(
                            objectMapper.writeValueAsBytes(item.content()), RuleContent.class);
            if (content.segments() == null || content.segments().isEmpty()) {
                throw invalid("编码规则缺少编码段");
            }
            return new RuleContent(
                    content.segments(), content.enabledValue() == null || content.enabledValue());
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw invalid("编码规则配置内容格式无效");
        }
    }

    private static BizException invalid(String detail) {
        return new BizException(ConfigErrors.CONFIG_PACKAGE_INVALID, detail);
    }

    private record RuleContent(List<Map<String, Object>> segments, Boolean enabledValue) {
        private boolean enabled() {
            return enabledValue == null || enabledValue;
        }
    }
}

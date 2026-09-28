package com.plant.eam.rule.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleRuleOutputDef;
import com.plant.eam.common.module.RuleOutputType;
import com.plant.eam.rule.domain.RuleErrors;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** 按模块声明的输出目录检查每行规则输出。 */
final class RuleOutputValidator {

    void validate(Map<String, Object> values, List<ModuleRuleOutputDef> definitions) {
        Map<String, ModuleRuleOutputDef> catalog =
                definitions.stream()
                        .collect(
                                java.util.stream.Collectors.toMap(
                                        ModuleRuleOutputDef::key, value -> value));
        for (String key : values.keySet()) {
            if (!catalog.containsKey(key)) throw invalid("输出键未在规则类型中声明");
        }
        values.forEach(
                (key, value) -> {
                    ModuleRuleOutputDef definition = catalog.get(key);
                    if (definition.multiple()) {
                        if (!(value instanceof List<?> items)) throw invalid("多值输出必须使用数组");
                        for (Object item : items) validateValue(definition.type(), item);
                    } else {
                        validateValue(definition.type(), value);
                    }
                });
    }

    private void validateValue(RuleOutputType type, Object value) {
        if (value == null) throw invalid("输出值不能为 null");
        boolean valid =
                switch (type) {
                    case STRING, DICT, ORG, PERSON, ROLE, FLOW_CODE, TEXT ->
                            value instanceof String;
                    case NUMBER, MONEY -> value instanceof Number;
                    case INTEGER, DURATION_MIN -> integral(value);
                    case BOOLEAN -> value instanceof Boolean;
                    case APPROVER_SPEC -> value instanceof Map<?, ?>;
                    case JSON -> value instanceof Map<?, ?> || value instanceof List<?>;
                };
        if (!valid) throw invalid("输出值与声明类型不匹配");
        if (type == RuleOutputType.JSON) {
            throw invalid("JSON 输出的规则集类型尚未提供可验证的 JSON Schema");
        }
        if (type == RuleOutputType.APPROVER_SPEC) {
            throw invalid("APPROVER_SPEC 输出结构尚未明确（Q-110）");
        }
    }

    private boolean integral(Object value) {
        if (!(value instanceof Number)) return false;
        try {
            return new BigDecimal(value.toString()).stripTrailingZeros().scale() <= 0;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    private BizException invalid(String detail) {
        return new BizException(RuleErrors.OUTPUT_INVALID, detail);
    }
}

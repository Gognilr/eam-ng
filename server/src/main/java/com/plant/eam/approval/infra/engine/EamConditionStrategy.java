package com.plant.eam.approval.infra.engine;

import com.plant.eam.rule.api.ConditionEvaluator;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.RuleFactCatalogApi;
import java.util.Map;
import org.dromara.warm.flow.core.strategy.ConditionStrategy;
import org.dromara.warm.flow.core.utils.ExpressionUtil;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Routes Warm-Flow condition evaluation through the shared rule condition contract. */
@Component
public class EamConditionStrategy implements ConditionStrategy {

    private final ObjectMapper objectMapper;
    private final ConditionEvaluator conditionEvaluator;
    private final RuleFactCatalogApi factCatalogApi;

    public EamConditionStrategy(
            ObjectMapper objectMapper,
            ConditionEvaluator conditionEvaluator,
            RuleFactCatalogApi factCatalogApi) {
        this.objectMapper = objectMapper;
        this.conditionEvaluator = conditionEvaluator;
        this.factCatalogApi = factCatalogApi;
        ExpressionUtil.setExpression(this);
    }

    @Override
    public String getType() {
        return "EAM_JSON";
    }

    @Override
    public Boolean eval(String expression, Map<String, Object> variables) {
        try {
            JsonNode envelope = objectMapper.readTree(expression);
            String docType = envelope.path("docType").asString(null);
            JsonNode condition = envelope.path("condition");
            if (docType == null || !condition.isObject()) {
                throw new IllegalArgumentException("审批条件表达式无效");
            }
            return conditionEvaluator.test(
                    condition, new Facts(variables), factCatalogApi.factsForDocType(docType));
        } catch (JacksonException exception) {
            throw new IllegalArgumentException("审批条件表达式无效", exception);
        }
    }
}

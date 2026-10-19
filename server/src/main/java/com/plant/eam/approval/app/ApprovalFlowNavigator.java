package com.plant.eam.approval.app;

import com.plant.eam.approval.api.ApprovalFlowDefinition;
import com.plant.eam.approval.api.ApprovalFlowNodeDefinition;
import com.plant.eam.approval.api.ApprovalTransitionDefinition;
import com.plant.eam.approval.domain.ApprovalErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.rule.api.ConditionEvaluator;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.RuleFactCatalogApi;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Evaluates ordered approval transitions with the shared rule condition engine. */
@Component
public class ApprovalFlowNavigator {

    private final RuleFactCatalogApi factCatalogApi;
    private final ConditionEvaluator conditionEvaluator;

    public ApprovalFlowNavigator(
            RuleFactCatalogApi factCatalogApi, ConditionEvaluator conditionEvaluator) {
        this.factCatalogApi = factCatalogApi;
        this.conditionEvaluator = conditionEvaluator;
    }

    public String nextNode(
            ApprovalFlowDefinition definition, String nodeCode, Map<String, Object> facts) {
        ApprovalFlowNodeDefinition node =
                definition.nodes().stream()
                        .filter(candidate -> candidate.nodeCode().equals(nodeCode))
                        .findFirst()
                        .orElseThrow(
                                () -> new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID));
        Facts input = new Facts(facts);
        for (ApprovalTransitionDefinition transition : node.transitions()) {
            if (conditionEvaluator.test(
                    transition.condition(),
                    input,
                    factCatalogApi.factsForDocType(definition.docType()))) {
                return transition.nextNodeCode();
            }
        }
        throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
    }
}

package com.plant.eam.approval.app;

import com.plant.eam.approval.api.ApprovalFlowDefinition;
import com.plant.eam.approval.api.ApprovalFlowNodeDefinition;
import com.plant.eam.approval.api.ApprovalTransitionDefinition;
import com.plant.eam.approval.api.ApproverStrategyDefinition;
import com.plant.eam.approval.domain.ApprovalErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleRuleFactDef;
import com.plant.eam.common.module.RuleFactType;
import com.plant.eam.rule.api.ConditionEvaluator;
import com.plant.eam.rule.api.RuleFactCatalogApi;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class ApprovalFlowValidator {

    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    private static final Set<String> STRATEGY_TYPES =
            Set.of(
                    "TERRITORY_DUTY",
                    "SPECIALTY_ENGINEER",
                    "QUALIFICATION",
                    "ORG_LEVEL",
                    "ORG_DUTY",
                    "SUPERVISOR",
                    "FIELD",
                    "USERS");
    private static final Set<String> MULTI_MODES = Set.of("SEQUENTIAL", "ALL", "ANY");

    private final RuleFactCatalogApi factCatalogApi;
    private final ConditionEvaluator conditionEvaluator;

    public ApprovalFlowValidator(
            RuleFactCatalogApi factCatalogApi, ConditionEvaluator conditionEvaluator) {
        this.factCatalogApi = factCatalogApi;
        this.conditionEvaluator = conditionEvaluator;
    }

    public void validate(ApprovalFlowDefinition definition) {
        if (definition == null
                || !code(definition.flowCode())
                || blank(definition.name())
                || !code(definition.docType())
                || !code(definition.gateCode())
                || blank(definition.entryNodeCode())
                || definition.nodes().isEmpty()) {
            throw invalid();
        }
        List<ModuleRuleFactDef> facts = factCatalogApi.factsForDocType(definition.docType());
        Map<String, ModuleRuleFactDef> factsByKey = new HashMap<>();
        facts.forEach(fact -> factsByKey.put(fact.key(), fact));
        Map<String, ApprovalFlowNodeDefinition> nodes = new HashMap<>();
        for (ApprovalFlowNodeDefinition node : definition.nodes()) {
            if (blank(node.nodeCode())
                    || blank(node.nodeName())
                    || nodes.putIfAbsent(node.nodeCode(), node) != null) {
                throw invalid();
            }
            if (node.approvers().isEmpty()
                    || node.fallback().isEmpty()
                    || node.transitions().isEmpty()
                    || !MULTI_MODES.contains(node.multiMode())
                    || node.excludeApplicant() == null
                    || node.allowAddSign() == null
                    || node.allowTransfer() == null
                    || node.signatureRequired() == null
                    || !"ANY_PREVIOUS".equals(node.returnTargets())
                    || (node.timeoutMinutes() != null && node.timeoutMinutes() < 1)) {
                throw invalid();
            }
            node.approvers().forEach(strategy -> validateStrategy(strategy, factsByKey));
            node.fallback().forEach(strategy -> validateStrategy(strategy, factsByKey));
            node.cc().forEach(strategy -> validateStrategy(strategy, factsByKey));
            validateTransitions(node.transitions(), facts);
        }
        if (!nodes.containsKey(definition.entryNodeCode())) throw invalid();
        for (ApprovalFlowNodeDefinition node : nodes.values()) {
            for (ApprovalTransitionDefinition transition : node.transitions()) {
                if (!"end".equals(transition.nextNodeCode())
                        && !nodes.containsKey(transition.nextNodeCode())) throw invalid();
            }
        }
    }

    private void validateTransitions(
            List<ApprovalTransitionDefinition> transitions, List<ModuleRuleFactDef> facts) {
        ApprovalTransitionDefinition last = transitions.getLast();
        if (last.condition() == null
                || !last.condition().isObject()
                || last.condition().size() != 1
                || !last.condition().path("always").asBoolean(false)) {
            throw invalid();
        }
        for (ApprovalTransitionDefinition transition : transitions) {
            if (blank(transition.nextNodeCode()) || transition.condition() == null) throw invalid();
            conditionEvaluator.validate(transition.condition(), facts);
        }
    }

    private void validateStrategy(
            ApproverStrategyDefinition strategy, Map<String, ModuleRuleFactDef> facts) {
        if (strategy == null || !STRATEGY_TYPES.contains(strategy.type())) throw invalid();
        switch (strategy.type()) {
            case "TERRITORY_DUTY" -> {
                requireFact(strategy.orgField(), facts, RuleFactType.ORG);
                if (blank(strategy.orgType()) || blank(strategy.dutyCode())) throw invalid();
            }
            case "SPECIALTY_ENGINEER" -> {
                requireFact(
                        strategy.specialtyField(), facts, RuleFactType.STRING, RuleFactType.DICT);
                if (blank(strategy.orgTag())) throw invalid();
            }
            case "QUALIFICATION" -> {
                if (blank(strategy.qualType())) throw invalid();
                if (strategy.locationField() != null) {
                    requireFact(strategy.locationField(), facts, RuleFactType.LOCATION);
                }
            }
            case "ORG_LEVEL" -> {
                requireFact(strategy.orgField(), facts, RuleFactType.ORG);
                if (strategy.levelsUp() == null
                        || strategy.levelsUp() < 0
                        || strategy.minDutyRank() == null
                        || strategy.minDutyRank() < 0) throw invalid();
            }
            case "ORG_DUTY" -> {
                if (blank(strategy.dutyCode())
                        || ((strategy.orgTag() == null) == (strategy.orgId() == null)))
                    throw invalid();
            }
            case "SUPERVISOR" -> requireFact(strategy.orgField(), facts, RuleFactType.ORG);
            case "FIELD" -> requireFact(strategy.field(), facts, RuleFactType.STRING);
            case "USERS" -> {
                if (strategy.userIds().isEmpty()) throw invalid();
            }
            default -> throw invalid();
        }
    }

    private void requireFact(
            String key, Map<String, ModuleRuleFactDef> facts, RuleFactType... allowedTypes) {
        if (blank(key)) throw invalid();
        ModuleRuleFactDef fact = facts.get(key);
        if (fact == null) throw invalid();
        Set<RuleFactType> allowed = Set.of(allowedTypes);
        if (!allowed.contains(fact.type())) throw invalid();
    }

    private boolean code(String value) {
        return value != null && CODE.matcher(value).matches();
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static BizException invalid() {
        return new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
    }
}

package com.plant.eam.rule.api;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

public interface RuleEngine {
    /** 可选的建议值仅在已有生效版本时求值，不能替代必需的业务决策。 */
    default java.util.Optional<Decision> suggestion(String typeCode, Facts facts) {
        return java.util.Optional.empty();
    }

    Map<String, UUID> pin(Collection<String> typeCodes);

    Decision evaluate(String typeCode, UUID pinnedVersionId, Facts facts);

    Decision evaluateAndLog(
            String typeCode, UUID pinnedVersionId, Facts facts, String docType, UUID docId);

    default boolean published(String typeCode) {
        return false;
    }
}

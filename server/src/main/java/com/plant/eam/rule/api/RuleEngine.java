package com.plant.eam.rule.api;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

public interface RuleEngine {
    Map<String, UUID> pin(Collection<String> typeCodes);

    Decision evaluate(String typeCode, UUID pinnedVersionId, Facts facts);

    Decision evaluateAndLog(
            String typeCode, UUID pinnedVersionId, Facts facts, String docType, UUID docId);
}

package com.plant.eam.rule.api;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** 多个输出需保持同一行的业务关联。未发布返回空，已发布但无命中返回空行集。 */
public interface RuleMatchesApi {
    record Matches(UUID versionId, List<Map<String, Object>> rows) {}

    Optional<Matches> matchingRows(String typeCode, Facts facts);
}

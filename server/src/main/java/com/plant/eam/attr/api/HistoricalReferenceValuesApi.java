package com.plant.eam.attr.api;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Q-532：仅解析历史版本字段类型；调用者从服务器旧行取值并核业务对象WRITE。 */
public interface HistoricalReferenceValuesApi {
    HistoricalReferenceValues describe(
            UUID versionId, String scope, String scopeCode, JsonNode storedValues);
}

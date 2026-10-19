package com.plant.eam.attr.api;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Q-569：SE_REG当前模板完整字段校验；资产另核设备WRITE及真实REF/FILE授权。 */
public interface SpecialRegistrationValuesApi {
    /** Q-571：仅解析服务器旧登记所引用的SE_REG版本；不证明业务对象授权。 */
    HistoricalReferenceValues describeHistorical(UUID versionId, JsonNode storedValues);

    TemplateVersionRef requireFields(String kindCode, UUID expectedVersionId);

    SpecialRegistrationValuesResult validate(
            String kindCode, UUID expectedVersionId, JsonNode values);
}

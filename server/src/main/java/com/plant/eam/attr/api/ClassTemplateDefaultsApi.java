package com.plant.eam.attr.api;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Q-462：校验型号的部分通用默认参数，调用方须处于实际业务事务。 */
public interface ClassTemplateDefaultsApi {
    ClassTemplateDefaultsResult validate(UUID classId, UUID templateVersionId, JsonNode values);
}

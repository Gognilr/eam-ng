package com.plant.eam.attr.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public interface AttrTemplateApi {
    Optional<TemplateVersionRef> templateFor(String targetKind, String targetRef);

    /** 配置绑定元数据，包括尚未发布或停用的精确模板；调用方负责目标对象授权。 */
    boolean hasExactBinding(String targetKind, String targetRef);

    /** Q-567：包括停用/未发布的精确或通用配置；不证明可用版本或目标授权。 */
    boolean hasApplicableBinding(String targetKind, String targetRef);

    ValidationResult validate(UUID templateVersionId, JsonNode attrs, boolean forUpdate);

    ValidationResult validateScope(
            UUID templateVersionId,
            String scope,
            String scopeCode,
            JsonNode attrs,
            boolean forUpdate);

    JsonNode normalize(UUID templateVersionId, JsonNode attrs);

    JsonNode normalizeScope(UUID templateVersionId, String scope, String scopeCode, JsonNode attrs);

    List<FieldIndexEntry> fields(String targetKind, String targetRefOrNull);
}

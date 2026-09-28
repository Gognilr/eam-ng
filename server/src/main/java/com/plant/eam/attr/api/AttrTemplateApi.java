package com.plant.eam.attr.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public interface AttrTemplateApi {
    Optional<TemplateVersionRef> templateFor(String targetKind, String targetRef);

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

package com.plant.eam.asset.api;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import java.time.LocalDate;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** B01第9节/Q-561：保存的原始登记，不按当前模板重评历史。 */
@SchemaProperty(
        name = "attrs",
        schema =
                @Schema(
                        types = {"object"},
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public record SpecialRegistrationRef(
        UUID id,
        UUID equipmentId,
        String regCertNo,
        String registerCode,
        String deviceCode,
        String internalNo,
        String inspectionOrg,
        LocalDate lastInspectionDate,
        String inspectionConclusion,
        Integer inspectionCycleMonths,
        LocalDate nextInspectionDate,
        boolean nextDateManual,
        String safetyGrade,
        @Schema(hidden = true) JsonNode attrs,
        UUID attrVersionId,
        int version) {
    public SpecialRegistrationRef {
        attrs = attrs == null ? null : attrs.deepCopy();
    }

    @Override
    @Schema(hidden = true)
    public JsonNode attrs() {
        return attrs == null ? null : attrs.deepCopy();
    }
}

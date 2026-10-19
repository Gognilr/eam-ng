package com.plant.eam.asset.api;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** B01第9节/Q-554：保存时的原始评估结果，不由当前模型重算。 */
@SchemaProperty(
        name = "modelSnapshot",
        schema =
                @Schema(
                        types = {"object"},
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public record CriticalityAssessmentRef(
        UUID id,
        UUID equipmentId,
        int sScore,
        int eScore,
        int pScore,
        int mScore,
        int fScore,
        BigDecimal weightedScore,
        String resultLevel,
        String basis,
        @Schema(hidden = true) JsonNode modelSnapshot,
        UUID assessorId,
        OffsetDateTime assessedAt,
        String remark,
        int version) {
    public CriticalityAssessmentRef {
        modelSnapshot = modelSnapshot.deepCopy();
    }

    @Override
    @Schema(hidden = true)
    public JsonNode modelSnapshot() {
        return modelSnapshot.deepCopy();
    }
}

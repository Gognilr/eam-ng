package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import jakarta.validation.constraints.*;
import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

@Schema(
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties = {"attrs"})
@SchemaProperty(
        name = "attrs",
        schema =
                @Schema(
                        types = {"object"},
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public final class EquipmentCustomEventCreateRequest {
    private Integer version;
    private String recordTypeCode, title, description;
    private OffsetDateTime occurredAt;
    private UUID attrVersionId;
    private JsonNode attrs;

    @NotNull
    @Min(0)
    @Schema(
            types = {"integer"},
            format = "int32",
            minimum = "0",
            requiredMode = Schema.RequiredMode.REQUIRED,
            description = "父设备当前版本，不是履历事件版本")
    public Integer getVersion() {
        return version;
    }

    @JsonSetter("version")
    public void setVersion(JsonNode value) {
        if (value == null || value.isNull()) {
            version = null;
            return;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt())
            throw new IllegalArgumentException("设备版本必须为整数");
        version = value.asInt();
    }

    @NotBlank
    @Size(max = 40)
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    public String getRecordTypeCode() {
        return recordTypeCode;
    }

    public void setRecordTypeCode(String value) {
        recordTypeCode = value;
    }

    @NotNull
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    public OffsetDateTime getOccurredAt() {
        return occurredAt;
    }

    public void setOccurredAt(OffsetDateTime value) {
        occurredAt = value;
    }

    @NotBlank
    @Size(max = 200)
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    public String getTitle() {
        return title;
    }

    public void setTitle(String value) {
        title = value;
    }

    @Schema(types = {"string", "null"})
    public String getDescription() {
        return description;
    }

    public void setDescription(String value) {
        description = value;
    }

    @NotNull
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    public UUID getAttrVersionId() {
        return attrVersionId;
    }

    public void setAttrVersionId(UUID value) {
        attrVersionId = value;
    }

    @NotNull
    @Schema(hidden = true)
    public JsonNode getAttrs() {
        return attrs == null ? null : attrs.deepCopy();
    }

    public void setAttrs(JsonNode value) {
        attrs = value == null ? null : value.deepCopy();
    }

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("专属履历创建请求含未支持字段");
    }
}

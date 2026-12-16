package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;
import tools.jackson.databind.JsonNode;

/** B01第4节：设备变动申请动作请求；version 为申请行乐观锁版本，撤销必须写原因， 执行必须写执行时间。 */
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public final class EquipmentChangeActionRequest {
    private Integer version;
    private String reason;
    private OffsetDateTime executedAt;

    @NotNull
    @Min(0)
    @Schema(
            types = {"integer"},
            format = "int32",
            minimum = "0",
            requiredMode = Schema.RequiredMode.REQUIRED)
    public Integer getVersion() {
        return version;
    }

    @JsonSetter("version")
    public void setVersion(JsonNode value) {
        if (value == null
                || !value.isIntegralNumber()
                || !value.canConvertToInt()
                || value.asInt() < 0) {
            throw new IllegalArgumentException("申请版本必须为非负整数");
        }
        version = value.asInt();
    }

    @Schema(types = {"string", "null"})
    public String getReason() {
        return reason;
    }

    public void setReason(String value) {
        reason = value;
    }

    @Schema(
            types = {"string", "null"},
            format = "date-time")
    public OffsetDateTime getExecutedAt() {
        return executedAt;
    }

    public void setExecutedAt(OffsetDateTime value) {
        executedAt = value;
    }

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("设备变动申请动作请求含未支持字段");
    }
}

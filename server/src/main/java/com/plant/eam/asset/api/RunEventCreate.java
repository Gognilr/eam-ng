package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.time.OffsetDateTime;
import java.util.UUID;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record RunEventCreate(
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID equipmentId,
        @NotNull @PositiveOrZero @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0")
                Integer version,
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED) RunEventType eventType,
        @Schema(description = "发生时刻，缺省使用服务端当前时刻") OffsetDateTime occurredAt,
        @Size(max = 200) String remark,
        @Schema(description = "仅在确认本次连续启动需要推断上次停止时传 true") Boolean confirmed,
        OffsetDateTime inferredStopAt) {
    @JsonAnySetter
    public void rejectUnknown(String name, Object value) {
        throw new IllegalArgumentException("启停登记含未支持字段");
    }
}

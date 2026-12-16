package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.UUID;

/** B01第8/9节：设备变动申请创建严格请求；单号/状态/快照/申请人由服务器派生，未知字段拒绝。 */
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public final class EquipmentChangeCreateRequest {
    private String changeType;
    private UUID equipmentId;
    private UUID toLocationId;
    private UUID toOwnerOrgId;
    private String statusAfter;
    private String reason;
    private LocalDate plannedAt;

    @NotBlank
    @Schema(
            types = {"string"},
            requiredMode = Schema.RequiredMode.REQUIRED)
    public String getChangeType() {
        return changeType;
    }

    public void setChangeType(String value) {
        changeType = value;
    }

    @NotNull
    @Schema(
            types = {"string"},
            format = "uuid",
            requiredMode = Schema.RequiredMode.REQUIRED)
    public UUID getEquipmentId() {
        return equipmentId;
    }

    public void setEquipmentId(UUID value) {
        equipmentId = value;
    }

    @Schema(
            types = {"string", "null"},
            format = "uuid")
    public UUID getToLocationId() {
        return toLocationId;
    }

    public void setToLocationId(UUID value) {
        toLocationId = value;
    }

    @Schema(
            types = {"string", "null"},
            format = "uuid")
    public UUID getToOwnerOrgId() {
        return toOwnerOrgId;
    }

    public void setToOwnerOrgId(UUID value) {
        toOwnerOrgId = value;
    }

    @Schema(types = {"string", "null"})
    public String getStatusAfter() {
        return statusAfter;
    }

    public void setStatusAfter(String value) {
        statusAfter = value;
    }

    @NotBlank
    @Schema(
            types = {"string"},
            requiredMode = Schema.RequiredMode.REQUIRED)
    public String getReason() {
        return reason;
    }

    public void setReason(String value) {
        reason = value;
    }

    @Schema(
            types = {"string", "null"},
            format = "date")
    public LocalDate getPlannedAt() {
        return plannedAt;
    }

    public void setPlannedAt(LocalDate value) {
        plannedAt = value;
    }

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("设备变动申请创建请求含未支持字段");
    }
}

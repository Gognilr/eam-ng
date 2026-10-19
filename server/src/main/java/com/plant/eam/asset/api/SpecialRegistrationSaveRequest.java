package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** B01第8/9节：特种设备登记PUT严格请求；未知字段拒绝，version为父设备聚合版本。 */
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
@SchemaProperty(
        name = "attrs",
        schema =
                @Schema(
                        types = {"object"},
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public final class SpecialRegistrationSaveRequest {
    private Integer version;
    private UUID attrVersionId;
    private String regCertNo;
    private String registerCode;
    private String deviceCode;
    private String internalNo;
    private String inspectionOrg;
    private LocalDate lastInspectionDate;
    private String inspectionConclusion;
    private Integer inspectionCycleMonths;
    private LocalDate nextInspectionDate;
    private Boolean nextDateManual;
    private String safetyGrade;
    private JsonNode attrs;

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
            throw new IllegalArgumentException("设备版本必须为非负整数");
        }
        version = value.asInt();
    }

    @Schema(
            types = {"string", "null"},
            format = "uuid")
    public UUID getAttrVersionId() {
        return attrVersionId;
    }

    public void setAttrVersionId(UUID value) {
        attrVersionId = value;
    }

    @Size(max = 60)
    @Schema(types = {"string", "null"})
    public String getRegCertNo() {
        return regCertNo;
    }

    public void setRegCertNo(String value) {
        regCertNo = value;
    }

    @Size(max = 60)
    @Schema(types = {"string", "null"})
    public String getRegisterCode() {
        return registerCode;
    }

    public void setRegisterCode(String value) {
        registerCode = value;
    }

    @Size(max = 60)
    @Schema(types = {"string", "null"})
    public String getDeviceCode() {
        return deviceCode;
    }

    public void setDeviceCode(String value) {
        deviceCode = value;
    }

    @Size(max = 60)
    @Schema(types = {"string", "null"})
    public String getInternalNo() {
        return internalNo;
    }

    public void setInternalNo(String value) {
        internalNo = value;
    }

    @Size(max = 200)
    @Schema(types = {"string", "null"})
    public String getInspectionOrg() {
        return inspectionOrg;
    }

    public void setInspectionOrg(String value) {
        inspectionOrg = value;
    }

    @Schema(
            types = {"string", "null"},
            format = "date")
    public LocalDate getLastInspectionDate() {
        return lastInspectionDate;
    }

    public void setLastInspectionDate(LocalDate value) {
        lastInspectionDate = value;
    }

    @Size(max = 100)
    @Schema(types = {"string", "null"})
    public String getInspectionConclusion() {
        return inspectionConclusion;
    }

    public void setInspectionConclusion(String value) {
        inspectionConclusion = value;
    }

    @Schema(
            types = {"integer", "null"},
            format = "int32")
    public Integer getInspectionCycleMonths() {
        return inspectionCycleMonths;
    }

    public void setInspectionCycleMonths(Integer value) {
        inspectionCycleMonths = value;
    }

    @Schema(
            types = {"string", "null"},
            format = "date")
    public LocalDate getNextInspectionDate() {
        return nextInspectionDate;
    }

    public void setNextInspectionDate(LocalDate value) {
        nextInspectionDate = value;
    }

    @Schema(types = {"boolean", "null"})
    public Boolean getNextDateManual() {
        return nextDateManual;
    }

    @JsonSetter("nextDateManual")
    public void setNextDateManual(JsonNode value) {
        if (value == null || value.isNull()) {
            nextDateManual = null;
            return;
        }
        if (!value.isBoolean()) throw new IllegalArgumentException("手工日期标记必须为布尔值或 null");
        nextDateManual = value.booleanValue();
    }

    @Size(max = 10)
    @Schema(types = {"string", "null"})
    public String getSafetyGrade() {
        return safetyGrade;
    }

    public void setSafetyGrade(String value) {
        safetyGrade = value;
    }

    @Schema(hidden = true)
    public JsonNode getAttrs() {
        return attrs == null ? null : attrs.deepCopy();
    }

    @JsonSetter("attrs")
    public void setAttrs(JsonNode value) {
        if (value == null || value.isNull()) {
            attrs = null;
            return;
        }
        if (!value.isObject()) throw new IllegalArgumentException("attrs 必须为对象");
        attrs = value.deepCopy();
    }

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("特种设备登记保存请求含未支持字段");
    }
}

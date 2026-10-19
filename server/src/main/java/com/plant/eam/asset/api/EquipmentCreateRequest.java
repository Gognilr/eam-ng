package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** 设备首次建账请求；系统字段、编号及后续状态/安装变更字段不属于客户端白名单。 */
@Schema(
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties = {
            "name",
            "classId",
            "manufacturerId",
            "modelId",
            "useStatus",
            "techStatus",
            "specialEquipment",
            "attrs",
            "attrVersionId"
        })
@SchemaProperty(
        name = "attrs",
        schema =
                @Schema(
                        types = {"object"},
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public final class EquipmentCreateRequest {
    private String name;
    private UUID classId;
    private UUID manufacturerId;
    private UUID modelId;
    private UUID locationId;
    private UUID custodianOrgId;
    private String useStatus;
    private String techStatus;
    private String serialNo;
    private LocalDate manufactureDate;
    private LocalDate commissionDate;
    private Boolean specialEquipment;
    private String seKindCode;
    private String seCatalogCode;
    private String assetCategoryCode;
    private String finAssetNo;
    private String designTagNo;
    private Integer dynamicSealCount;
    private Integer staticSealCount;
    private String remark;
    private JsonNode attrs;
    private UUID attrVersionId;

    @NotBlank
    @Size(min = 1, max = 100)
    @Schema(
            types = {"string"},
            requiredMode = Schema.RequiredMode.REQUIRED)
    public String getName() {
        return name;
    }

    @JsonSetter("name")
    public void setName(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("设备名称不能为空");
        name = value;
    }

    @NotNull
    @Schema(
            types = {"string"},
            format = "uuid",
            requiredMode = Schema.RequiredMode.REQUIRED)
    public UUID getClassId() {
        return classId;
    }

    @JsonSetter("classId")
    public void setClassId(UUID value) {
        if (value == null) throw new IllegalArgumentException("设备类别不能为空");
        classId = value;
    }

    @NotNull
    @Schema(
            types = {"string"},
            format = "uuid",
            requiredMode = Schema.RequiredMode.REQUIRED)
    public UUID getManufacturerId() {
        return manufacturerId;
    }

    @JsonSetter("manufacturerId")
    public void setManufacturerId(UUID value) {
        if (value == null) throw new IllegalArgumentException("制造商不能为空");
        manufacturerId = value;
    }

    @NotNull
    @Schema(
            types = {"string"},
            format = "uuid",
            requiredMode = Schema.RequiredMode.REQUIRED)
    public UUID getModelId() {
        return modelId;
    }

    @JsonSetter("modelId")
    public void setModelId(UUID value) {
        if (value == null) throw new IllegalArgumentException("设备型号不能为空");
        modelId = value;
    }

    @Schema(
            types = {"string", "null"},
            format = "uuid")
    public UUID getLocationId() {
        return locationId;
    }

    @JsonSetter("locationId")
    public void setLocationId(UUID value) {
        locationId = value;
    }

    @Schema(
            types = {"string", "null"},
            format = "uuid")
    public UUID getCustodianOrgId() {
        return custodianOrgId;
    }

    @JsonSetter("custodianOrgId")
    public void setCustodianOrgId(UUID value) {
        custodianOrgId = value;
    }

    @NotBlank
    @Size(max = 16)
    @Pattern(regexp = "RUNNING|STANDBY|UNDER_REPAIR|OUTSOURCED|IDLE")
    @Schema(
            types = {"string"},
            requiredMode = Schema.RequiredMode.REQUIRED)
    public String getUseStatus() {
        return useStatus;
    }

    @JsonSetter("useStatus")
    public void setUseStatus(String value) {
        useStatus = value;
    }

    @NotBlank
    @Size(max = 12)
    @Pattern(regexp = "GOOD|DEFECTIVE|BAD")
    @Schema(
            types = {"string"},
            requiredMode = Schema.RequiredMode.REQUIRED)
    public String getTechStatus() {
        return techStatus;
    }

    @JsonSetter("techStatus")
    public void setTechStatus(String value) {
        techStatus = value;
    }

    @Size(max = 100)
    @Schema(types = {"string", "null"})
    public String getSerialNo() {
        return serialNo;
    }

    @JsonSetter("serialNo")
    public void setSerialNo(String value) {
        serialNo = value;
    }

    @Schema(
            types = {"string", "null"},
            format = "date")
    public LocalDate getManufactureDate() {
        return manufactureDate;
    }

    @JsonSetter("manufactureDate")
    public void setManufactureDate(LocalDate value) {
        manufactureDate = value;
    }

    @Schema(
            types = {"string", "null"},
            format = "date")
    public LocalDate getCommissionDate() {
        return commissionDate;
    }

    @JsonSetter("commissionDate")
    public void setCommissionDate(LocalDate value) {
        commissionDate = value;
    }

    @NotNull
    @Schema(
            types = {"boolean"},
            requiredMode = Schema.RequiredMode.REQUIRED)
    public Boolean getSpecialEquipment() {
        return specialEquipment;
    }

    @JsonSetter("specialEquipment")
    public void setSpecialEquipment(JsonNode value) {
        if (value == null || !value.isBoolean()) throw new IllegalArgumentException("特种设备标记必须为布尔值");
        specialEquipment = value.booleanValue();
    }

    @Size(max = 32)
    @Schema(types = {"string", "null"})
    public String getSeKindCode() {
        return seKindCode;
    }

    @JsonSetter("seKindCode")
    public void setSeKindCode(String value) {
        seKindCode = value;
    }

    @Size(max = 32)
    @Schema(types = {"string", "null"})
    public String getSeCatalogCode() {
        return seCatalogCode;
    }

    @JsonSetter("seCatalogCode")
    public void setSeCatalogCode(String value) {
        seCatalogCode = value;
    }

    @Size(max = 32)
    @Schema(types = {"string", "null"})
    public String getAssetCategoryCode() {
        return assetCategoryCode;
    }

    @JsonSetter("assetCategoryCode")
    public void setAssetCategoryCode(String value) {
        assetCategoryCode = value;
    }

    @Size(max = 50)
    @Schema(types = {"string", "null"})
    public String getFinAssetNo() {
        return finAssetNo;
    }

    @JsonSetter("finAssetNo")
    public void setFinAssetNo(String value) {
        finAssetNo = value;
    }

    @Size(max = 50)
    @Schema(types = {"string", "null"})
    public String getDesignTagNo() {
        return designTagNo;
    }

    @JsonSetter("designTagNo")
    public void setDesignTagNo(String value) {
        designTagNo = value;
    }

    @Min(0)
    @Schema(
            types = {"integer", "null"},
            format = "int32",
            minimum = "0")
    public Integer getDynamicSealCount() {
        return dynamicSealCount;
    }

    @JsonSetter("dynamicSealCount")
    public void setDynamicSealCount(JsonNode value) {
        dynamicSealCount = nonNegativeCount(value, "动密封数量");
    }

    @Min(0)
    @Schema(
            types = {"integer", "null"},
            format = "int32",
            minimum = "0")
    public Integer getStaticSealCount() {
        return staticSealCount;
    }

    @JsonSetter("staticSealCount")
    public void setStaticSealCount(JsonNode value) {
        staticSealCount = nonNegativeCount(value, "静密封数量");
    }

    private Integer nonNegativeCount(JsonNode value, String label) {
        if (value == null || value.isNull()) return null;
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 0) {
            throw new IllegalArgumentException(label + "必须为非负整数或 null");
        }
        return value.asInt();
    }

    @Size(max = 500)
    @Schema(types = {"string", "null"})
    public String getRemark() {
        return remark;
    }

    @JsonSetter("remark")
    public void setRemark(String value) {
        remark = value;
    }

    @NotNull
    @Schema(hidden = true)
    public JsonNode getAttrs() {
        return attrs == null ? null : attrs.deepCopy();
    }

    @JsonSetter("attrs")
    public void setAttrs(JsonNode value) {
        if (value == null || !value.isObject()) throw new IllegalArgumentException("attrs 必须为对象");
        attrs = value.deepCopy();
    }

    @NotNull
    @Schema(
            types = {"string"},
            format = "uuid",
            requiredMode = Schema.RequiredMode.REQUIRED)
    public UUID getAttrVersionId() {
        return attrVersionId;
    }

    @JsonSetter("attrVersionId")
    public void setAttrVersionId(UUID value) {
        attrVersionId = value;
    }

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("设备首次建账请求含未支持字段");
    }
}

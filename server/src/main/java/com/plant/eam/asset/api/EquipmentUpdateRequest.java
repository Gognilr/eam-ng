package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** 设备 PUT 更新白名单；provided 标记仅在服务端反序列化时记录。 */
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
@SchemaProperty(
        name = "attrs",
        schema =
                @Schema(
                        types = {"object"},
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public final class EquipmentUpdateRequest {
    private Integer version;
    private String name;
    private UUID classId;
    private UUID manufacturerId;
    private UUID modelId;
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
    private final Set<String> provided = new HashSet<>();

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

    @Size(min = 1, max = 100)
    @Schema(types = {"string"})
    public String getName() {
        return name;
    }

    @JsonSetter("name")
    public void setName(String value) {
        provided.add("name");
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("设备名称不能为空");
        }
        name = value;
    }

    @Schema(
            types = {"string"},
            format = "uuid")
    public UUID getClassId() {
        return classId;
    }

    @JsonSetter("classId")
    public void setClassId(UUID value) {
        provided.add("classId");
        if (value == null) throw new IllegalArgumentException("设备类别不能为空");
        classId = value;
    }

    @Schema(
            types = {"string"},
            format = "uuid")
    public UUID getManufacturerId() {
        return manufacturerId;
    }

    @JsonSetter("manufacturerId")
    public void setManufacturerId(UUID value) {
        provided.add("manufacturerId");
        if (value == null) throw new IllegalArgumentException("制造商不能为空");
        manufacturerId = value;
    }

    @Schema(
            types = {"string"},
            format = "uuid")
    public UUID getModelId() {
        return modelId;
    }

    @JsonSetter("modelId")
    public void setModelId(UUID value) {
        provided.add("modelId");
        if (value == null) throw new IllegalArgumentException("设备型号不能为空");
        modelId = value;
    }

    @Size(max = 100)
    @Schema(types = {"string", "null"})
    public String getSerialNo() {
        return serialNo;
    }

    @JsonSetter("serialNo")
    public void setSerialNo(String value) {
        provided.add("serialNo");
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
        provided.add("manufactureDate");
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
        provided.add("commissionDate");
        commissionDate = value;
    }

    @Schema(types = {"boolean"})
    public Boolean getSpecialEquipment() {
        return specialEquipment;
    }

    @JsonSetter("specialEquipment")
    public void setSpecialEquipment(JsonNode value) {
        provided.add("specialEquipment");
        if (value == null || value.isNull()) {
            throw new IllegalArgumentException("特种设备标记必须为布尔值");
        }
        if (!value.isBoolean()) throw new IllegalArgumentException("特种设备标记必须为布尔值或 null");
        specialEquipment = value.booleanValue();
    }

    @Size(max = 32)
    @Schema(types = {"string", "null"})
    public String getSeKindCode() {
        return seKindCode;
    }

    @JsonSetter("seKindCode")
    public void setSeKindCode(String value) {
        provided.add("seKindCode");
        seKindCode = value;
    }

    @Size(max = 32)
    @Schema(types = {"string", "null"})
    public String getSeCatalogCode() {
        return seCatalogCode;
    }

    @JsonSetter("seCatalogCode")
    public void setSeCatalogCode(String value) {
        provided.add("seCatalogCode");
        seCatalogCode = value;
    }

    @Size(max = 32)
    @Schema(types = {"string", "null"})
    public String getAssetCategoryCode() {
        return assetCategoryCode;
    }

    @JsonSetter("assetCategoryCode")
    public void setAssetCategoryCode(String value) {
        provided.add("assetCategoryCode");
        assetCategoryCode = value;
    }

    @Size(max = 50)
    @Schema(types = {"string", "null"})
    public String getFinAssetNo() {
        return finAssetNo;
    }

    @JsonSetter("finAssetNo")
    public void setFinAssetNo(String value) {
        provided.add("finAssetNo");
        finAssetNo = value;
    }

    @Size(max = 50)
    @Schema(types = {"string", "null"})
    public String getDesignTagNo() {
        return designTagNo;
    }

    @JsonSetter("designTagNo")
    public void setDesignTagNo(String value) {
        provided.add("designTagNo");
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
        provided.add("dynamicSealCount");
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
        provided.add("staticSealCount");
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
        provided.add("remark");
        remark = value;
    }

    @Schema(hidden = true)
    public JsonNode getAttrs() {
        return attrs == null ? null : attrs.deepCopy();
    }

    @JsonSetter("attrs")
    public void setAttrs(JsonNode value) {
        provided.add("attrs");
        if (value == null || !value.isObject()) {
            throw new IllegalArgumentException("attrs 必须为对象");
        }
        attrs = value.deepCopy();
    }

    @Schema(
            types = {"string", "null"},
            format = "uuid")
    public UUID getAttrVersionId() {
        return attrVersionId;
    }

    @JsonSetter("attrVersionId")
    public void setAttrVersionId(UUID value) {
        provided.add("attrVersionId");
        attrVersionId = value;
    }

    @Schema(hidden = true)
    /** 保存待核对原件时须区分用户主动清空与未传字段。 */
    public Set<String> suppliedFields() {
        return Set.copyOf(provided);
    }

    public boolean provided(String name) {
        return provided.contains(name);
    }

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("设备更新请求含未支持字段");
    }
}

package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import tools.jackson.databind.JsonNode;

/** Q-535：整表完整请求，省略与null均不能充当空修订。 */
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public final class EquipmentSubRowsSaveRequest {
    private Integer version;
    private UUID attrVersionId;
    private List<EquipmentSubRowSaveItem> rows;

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
        if (value == null || value.isNull()) {
            version = null;
            return;
        }
        // 乐观锁只接受原始JSON整数，禁止小数截断和字符串隐式转换。
        if (!value.isIntegralNumber() || !value.canConvertToInt())
            throw new IllegalArgumentException("设备版本必须为整数");
        version = value.asInt();
    }

    @NotNull
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "uuid")
    public UUID getAttrVersionId() {
        return attrVersionId;
    }

    public void setAttrVersionId(UUID value) {
        attrVersionId = value;
    }

    @NotNull
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "完整有序行数组；空数组保存有效空修订")
    public List<@NotNull @Valid EquipmentSubRowSaveItem> getRows() {
        return rows;
    }

    public void setRows(List<EquipmentSubRowSaveItem> value) {
        rows = value == null ? null : List.copyOf(value);
    }

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("设备子表保存请求含未支持字段");
    }
}

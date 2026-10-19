package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import jakarta.validation.constraints.*;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Q-463/Q-486：身份固定，明确区分省略与显式清空；提供标记仅由服务端反序列化记录。 */
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
@SchemaProperty(
        name = "commonAttrs",
        schema =
                @Schema(
                        types = {"object", "null"},
                        additionalProperties = Schema.AdditionalPropertiesValue.TRUE))
public final class ModelUpdateRequest {
    private Integer version;
    private JsonNode commonAttrs;
    private UUID attrVersionId;
    private String remark;
    private boolean parametersProvided, templateVersionProvided, remarkProvided;

    @NotNull
    @Min(0)
    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer value) {
        version = value;
    }

    @Schema(hidden = true)
    public JsonNode getCommonAttrs() {
        return commonAttrs == null ? null : commonAttrs.deepCopy();
    }

    @JsonSetter("commonAttrs")
    public void setCommonAttrs(JsonNode value) {
        parametersProvided = true;
        commonAttrs = value == null ? null : value.deepCopy();
    }

    @Schema(
            types = {"string", "null"},
            format = "uuid")
    public UUID getAttrVersionId() {
        return attrVersionId;
    }

    @JsonSetter("attrVersionId")
    public void setAttrVersionId(UUID value) {
        templateVersionProvided = true;
        attrVersionId = value;
    }

    @Size(max = 300)
    @Schema(types = {"string", "null"})
    public String getRemark() {
        return remark;
    }

    @JsonSetter("remark")
    public void setRemark(String value) {
        remarkProvided = true;
        remark = value;
    }

    public boolean parametersProvided() {
        return parametersProvided;
    }

    public boolean templateVersionProvided() {
        return templateVersionProvided;
    }

    public boolean remarkProvided() {
        return remarkProvided;
    }

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("型号维护请求含未支持字段");
    }
}

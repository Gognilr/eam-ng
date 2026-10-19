package com.plant.eam.asset.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

/** Q-454/Q-484/Q-487：结构固定，策略省略保留、显式null清空；提供标记仅由服务器记录。 */
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public final class ClassificationUpdateRequest {
    private Integer version, sort;
    private String name, tagPrefix, forceCriticality, defaultSeKind;
    private boolean tagPrefixProvided, forceCriticalityProvided, defaultSeKindProvided;

    public ClassificationUpdateRequest() {}

    public ClassificationUpdateRequest(Integer version, String name, Integer sort) {
        this.version = version;
        this.name = name;
        this.sort = sort;
    }

    @NotNull
    @Min(0)
    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer value) {
        version = value;
    }

    @NotBlank
    @Size(max = 100)
    public String getName() {
        return name;
    }

    public void setName(String value) {
        name = value;
    }

    @NotNull
    public Integer getSort() {
        return sort;
    }

    public void setSort(Integer value) {
        sort = value;
    }

    @Size(min = 1, max = 8)
    @Pattern(regexp = "[A-Z0-9-]+")
    @Schema(types = {"string", "null"})
    public String getTagPrefix() {
        return tagPrefix;
    }

    @JsonSetter("tagPrefix")
    public void setTagPrefix(String value) {
        tagPrefixProvided = true;
        tagPrefix = value;
    }

    // 规格：主数据标准第10节固定等级骨架，不在这里设置定级权重或阈值。
    @Pattern(regexp = "[ABC]")
    @Schema(types = {"string", "null"})
    public String getForceCriticality() {
        return forceCriticality;
    }

    @JsonSetter("forceCriticality")
    public void setForceCriticality(String value) {
        forceCriticalityProvided = true;
        forceCriticality = value;
    }

    @Size(min = 1, max = 32)
    @Pattern(regexp = ".*\\S.*")
    @Schema(types = {"string", "null"})
    public String getDefaultSeKind() {
        return defaultSeKind;
    }

    @JsonSetter("defaultSeKind")
    public void setDefaultSeKind(String value) {
        defaultSeKindProvided = true;
        defaultSeKind = value;
    }

    public Integer version() {
        return version;
    }

    public String name() {
        return name;
    }

    public Integer sort() {
        return sort;
    }

    public boolean tagPrefixProvided() {
        return tagPrefixProvided;
    }

    public boolean forceCriticalityProvided() {
        return forceCriticalityProvided;
    }

    public boolean defaultSeKindProvided() {
        return defaultSeKindProvided;
    }

    public boolean policyProvided() {
        return tagPrefixProvided || forceCriticalityProvided || defaultSeKindProvided;
    }

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object value) {
        throw new IllegalArgumentException("分类维护请求含未支持字段");
    }
}

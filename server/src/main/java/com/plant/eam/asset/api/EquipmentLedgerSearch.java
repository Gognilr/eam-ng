package com.plant.eam.asset.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.*;
import tools.jackson.databind.JsonNode;

/** W02 仅查询所选可见子类的当前实物。条件沿用 P2 §1.1 的 all 和比较叶子。 */
public record EquipmentLedgerSearch(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID classId,
        UUID locationId,
        String q,
        @Schema(description = "首次取字段时省略，使用参数时传回当前发布版本") UUID versionId,
        @Schema(description = "listable 路径，成对参数按侧选择") List<String> columns,
        @Schema(description = "依次按 listable 路径,asc 或 路径,desc 排序，缺值排后") List<String> sort,
        @Schema(implementation = LedgerCondition.class) JsonNode condition,
        @Schema(defaultValue = "1", minimum = "1") Integer page,
        @Schema(defaultValue = "20", minimum = "1", maximum = "500") Integer size) {
    public record LedgerCondition(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<LedgerComparison> all) {}

    public record LedgerComparison(
            @Schema(
                            requiredMode = Schema.RequiredMode.REQUIRED,
                            description = "equipment.attr. 加 searchable 字段路径")
                    String fact,
            @Schema(
                            requiredMode = Schema.RequiredMode.REQUIRED,
                            description = "P2 比较运算符，取字段 operators 列表")
                    String op,
            @Schema(
                            oneOf = {
                                String.class,
                                BigDecimal.class,
                                String[].class,
                                BigDecimal[].class
                            },
                            description = "区间含两端，布尔判断不传此项")
                    Object value) {}
}

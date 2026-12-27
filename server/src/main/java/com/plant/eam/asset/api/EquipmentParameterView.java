package com.plant.eam.asset.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.*;

/** W03 只读展示，引用仅含已核权名称。 */
public record EquipmentParameterView(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID equipmentId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int version,
        @Schema(
                        types = {"string", "null"},
                        format = "uuid",
                        description = "可解释的原模板版本，缺失或不匹配时为空")
                UUID attrVersionId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
                List<EquipmentParameterRow> parameters) {
    public EquipmentParameterView {
        parameters = List.copyOf(parameters);
    }

    public record EquipmentParameterRow(
            @Schema(types = {"string", "null"}) String groupName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            @Schema(types = {"string", "null"}) String unit,
            @Schema(
                            requiredMode = Schema.RequiredMode.REQUIRED,
                            description = "按原顺序的展示文本，数值保留存储精度，不可见或未填写时为空数组")
                    List<String> values) {
        public EquipmentParameterRow {
            values = List.copyOf(values);
        }
    }
}

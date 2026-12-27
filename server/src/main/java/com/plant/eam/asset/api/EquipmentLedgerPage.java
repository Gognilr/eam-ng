package com.plant.eam.asset.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.*;

/** W02 查询与本次授权、模板相符的参数目录和分页实物。 */
public record EquipmentLedgerPage(
        @Schema(
                        types = {"string", "null"},
                        format = "uuid")
                UUID versionId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<LedgerField> fields,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<LedgerItem> items,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long total,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int page,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int size) {
    public EquipmentLedgerPage {
        fields = List.copyOf(fields);
        items = List.copyOf(items);
    }

    public record LedgerField(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String fieldPath,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String label,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String dataType,
            @Schema(types = {"string", "null"}) String unitCode,
            @Schema(types = {"string", "null"}) String dictType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "单选枚举编码和名称")
                    Map<String, String> options,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean searchable,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean listable,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> operators) {}

    public record LedgerItem(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) EquipmentLedgerRef equipment,
            @Schema(
                            requiredMode = Schema.RequiredMode.REQUIRED,
                            description = "以路径为键，仅返回相容且有值的所选列，数值为原精度十进制文本")
                    Map<String, String> values) {
        public LedgerItem {
            values = Map.copyOf(values);
        }
    }
}

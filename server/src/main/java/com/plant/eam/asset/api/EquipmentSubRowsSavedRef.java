package com.plant.eam.asset.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/** Q-535：已保存修订回执，rowIds按请求行顺序；完整行仍从当前GET读取。 */
@Schema(requiredProperties = {"equipmentId", "version", "revisionId", "revisionNo", "rowIds"})
public record EquipmentSubRowsSavedRef(
        UUID equipmentId, int version, UUID revisionId, int revisionNo, List<UUID> rowIds) {
    public EquipmentSubRowsSavedRef {
        rowIds = List.copyOf(rowIds);
    }
}

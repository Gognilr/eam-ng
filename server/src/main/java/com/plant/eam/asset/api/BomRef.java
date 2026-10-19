package com.plant.eam.asset.api;

import java.math.BigDecimal;
import java.util.UUID;

/** B01第9节/Q-555/Q-557：本父有效BOM原值，不补型号继承或U8当前信息。 */
public record BomRef(
        UUID id,
        UUID equipmentId,
        UUID modelId,
        String partCode,
        String partName,
        String u8InvCode,
        BigDecimal qty,
        String unit,
        boolean keySpare,
        BigDecimal minStockQty,
        int sort,
        String remark,
        int version) {}

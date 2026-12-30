package com.plant.eam.spare.api;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

/** B02 当前获权机旁行。时间为本地最后变动，不表示外库同步或可领承诺。 */
public interface SideAvailabilityApi {
    record StockPosition(
            UUID storeId,
            String storeName,
            UUID itemId,
            String code,
            String name,
            String unit,
            BigDecimal quantity,
            OffsetDateTime changedAt) {}

    List<StockPosition> positions();
}

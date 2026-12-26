package com.plant.eam.spare.api;

import java.util.*;

/** Q-657 仅提供有权机旁物料名称和单位，不提供跨库数量和金额。 */
public interface SideStockChoices {
    record SideChoice(UUID storeId, String storeName, UUID itemId, String itemName, String unit) {}

    List<SideChoice> choices();
}

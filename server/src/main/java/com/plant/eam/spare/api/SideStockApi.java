package com.plant.eam.spare.api;

import java.math.BigDecimal;
import java.util.UUID;

/** Q-598 由来源单据提供已核实的稳定变动号和原退回依据。 */
public interface SideStockApi {
    record Change(
            UUID change, UUID line, UUID store, UUID item, BigDecimal quantity, UUID original) {}

    record Balance(String name, String unit, BigDecimal quantity) {}

    Balance read(UUID store, UUID item);

    UUID post(UUID order, String number, Change change);
}

package com.plant.eam.asset.spi;

import java.util.UUID;

/** Q-433：可信业务提供方校验占用；缺提供方必须拒绝停用。 */
public interface LocationUsageGuard {
    boolean canDisable(UUID locationId);
}

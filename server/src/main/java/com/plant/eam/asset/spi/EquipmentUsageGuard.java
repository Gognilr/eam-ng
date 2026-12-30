package com.plant.eam.asset.spi;

import java.util.UUID;

public interface EquipmentUsageGuard {
    boolean blocked(UUID equipment);
}

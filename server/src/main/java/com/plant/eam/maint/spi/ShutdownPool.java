package com.plant.eam.maint.spi;

import java.util.UUID;

public interface ShutdownPool {
    UUID transfer(
            UUID order,
            UUID equipment,
            String content,
            String priority,
            String shutdown,
            java.math.BigDecimal hours,
            java.math.BigDecimal cost);
}

package com.plant.eam.schedule.spi;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/** Supplies accumulated equipment runtime for runtime-triggered rules. */
public interface RuntimeProvider {

    BigDecimal cumulativeHours(UUID equipmentId, OffsetDateTime at);
}

package com.plant.eam.asset.api;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/** B01 §6。读取按当前身份和实物范围复核。业务来源登记须在来源事务内完成。 */
public interface RuntimeApi {
    void recordRunEvent(RunEventCmd cmd);

    BigDecimal cumulativeHours(UUID equipmentId, OffsetDateTime at);

    BigDecimal hoursBetween(UUID equipmentId, OffsetDateTime from, OffsetDateTime to);

    boolean isRunning(UUID equipmentId);
}

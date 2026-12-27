package com.plant.eam.asset.api;

import com.plant.eam.common.api.DomainEvent;
import java.util.UUID;

/** B01 §12。作废后存在配对缺口，通知对象由当前规则确定。 */
public record RunEventInconsistent(UUID equipmentId, UUID eventId, int version)
        implements DomainEvent {
    public static final String TYPE = "asset.run-event.inconsistent";
}

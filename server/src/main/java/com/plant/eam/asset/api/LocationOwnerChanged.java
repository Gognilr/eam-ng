package com.plant.eam.asset.api;

import java.time.OffsetDateTime;
import java.util.UUID;

/** asset.location.owner-changed；消费者使用提交后监听，affectedCount不含目标节点。 */
public record LocationOwnerChanged(
        UUID locationId,
        UUID oldOwnerOrgId,
        UUID newOwnerOrgId,
        int affectedCount,
        OffsetDateTime changedAt)
        implements com.plant.eam.common.api.DomainEvent {
    public static final String TYPE = "asset.location.owner-changed";
}

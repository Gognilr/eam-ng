package com.plant.eam.asset.api;

import java.util.Optional;
import java.util.UUID;

/** Q-432：面向当前可信操作者，范围外不能读取；后台提供方须另有批准契约。 */
public interface LocationApi {
    LocationRef get(UUID id);

    Optional<LocationRef> byTag(String tagNo);

    UUID effectiveOwner(UUID locationId);

    UUID unitOf(UUID locationId);

    boolean isUnder(UUID locationId, UUID ancestorId);
}

package com.plant.eam.asset.api;

import java.util.*;

/** 定时处理只复核当前授权的精确实物。 */
public interface MaintenanceAssetApi {
    Optional<EquipmentRef> locked(UUID actor, UUID id);
}

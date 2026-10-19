package com.plant.eam.asset.api;

import java.util.List;
import java.util.UUID;

/** B01第8节/Q-507：维护资源读取要求edit权限及父设备READ，保留旧版本原行。 */
public interface EquipmentSubRowApi {
    List<EquipmentSubRowRef> list(UUID equipmentId, String subtableCode);
}

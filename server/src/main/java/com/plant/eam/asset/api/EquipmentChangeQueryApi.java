package com.plant.eam.asset.api;

import java.util.UUID;

/** B01/Q-566：设备变动申请只读，不开放状态命令。 */
public interface EquipmentChangeQueryApi {
    EquipmentChangeRef get(UUID id);
}

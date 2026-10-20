package com.plant.eam.asset.api;

import com.plant.eam.common.PageResult;
import java.util.UUID;

/** B01/Q-566：设备变动申请只读，不开放状态命令。 */
public interface EquipmentChangeQueryApi {
    PageResult<EquipmentChangeRef> list(int page, int size);

    EquipmentChangeRef get(UUID id);
}

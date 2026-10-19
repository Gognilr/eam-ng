package com.plant.eam.asset.api;

import com.plant.eam.common.PageResult;
import java.util.UUID;

/** Q-555/Q-557：设备和型号BOM各自独立，功能权限和相应父READ范围均需满足。 */
public interface EquipmentBomApi {
    PageResult<BomRef> equipment(UUID equipmentId, int page, int size);

    PageResult<BomRef> model(UUID modelId, int page, int size);
}

package com.plant.eam.asset.api;

import com.plant.eam.common.PageResult;
import java.util.UUID;

/** B01第3.4节/Q-506：履历随父设备实时READ范围，历史原值及作废记录保留。 */
public interface EquipmentHistoryApi {
    PageResult<EquipmentInstallationRef> installations(UUID equipmentId, int page, int size);

    PageResult<EquipmentEventRef> timeline(UUID equipmentId, String eventType, int page, int size);
}

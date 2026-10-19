package com.plant.eam.asset.api;

import java.util.UUID;

/** B01/Q-561：特种设备登记原记录只读，不计算日期或修改设备。 */
public interface SpecialRegistrationApi {
    SpecialRegistrationRef get(UUID equipmentId);
}

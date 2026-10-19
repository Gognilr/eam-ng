package com.plant.eam.asset.api;

import com.plant.eam.common.PageResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** B01第6节/Q-500：读取要求可信身份、设备查看权限和EQUIPMENT实时范围。 */
public interface EquipmentApi {
    EquipmentRef get(UUID id);

    EquipmentFacts facts(UUID id);

    PageResult<EquipmentRef> list(int page, int size);

    Optional<EquipmentRef> byCode(String equipCode);

    Optional<EquipmentRef> installedAt(UUID locationId);

    List<EquipmentRef> sameGroup(UUID equipmentId);
}

package com.plant.eam.asset.api;

import java.util.UUID;

/** Q-508：原值详情读取要求可信身份、设备查看权限及实时三维范围。 */
public interface EquipmentArchiveApi {
    EquipmentArchiveRef get(UUID id);
}

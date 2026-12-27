package com.plant.eam.asset.api;

import java.util.List;
import java.util.UUID;

/** 当前操作者在指定子类中同时有台账读取和对象写范围的设备，供批量变更预览。 */
public interface EquipmentSelectionApi {
    List<EquipmentRef> writableInClass(UUID classId);
}

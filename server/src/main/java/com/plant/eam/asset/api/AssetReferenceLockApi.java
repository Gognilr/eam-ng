package com.plant.eam.asset.api;

import java.util.UUID;

/** 限当前事务的主数据引用锁。常规引用仍经用户查询与对象范围，建档订阅只验事件事实。 */
public interface AssetReferenceLockApi {
    ClassificationRef lockClass(UUID id, boolean enabled);

    EquipmentRef lockEquipment(UUID id);

    LocationRef lockLocation(UUID id);

    boolean lockCreation(EquipmentCreated event);
}

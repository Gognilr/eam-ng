package com.plant.eam.org.api;

import java.util.UUID;

/** Q-495：新增组织默认引用的当前可见范围、启用状态与拥有方事务锁。 */
public interface OrgUnitVisibleReferenceApi {
    UUID lockActiveVisible(UUID organizationId);
}

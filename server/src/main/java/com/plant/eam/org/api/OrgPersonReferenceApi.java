package com.plant.eam.org.api;

import java.util.UUID;

/** Q-494：新增人员引用的当前可见范围、在职状态及拥有方事务锁。 */
public interface OrgPersonReferenceApi {
    UUID lockActiveVisible(UUID personId);
}

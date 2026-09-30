package com.plant.eam.audit.spi;

import java.util.UUID;

/** 实体所属模块负责领域类型的对象范围；不存在和范围外均返回 404。 */
public interface TrackedEntityScopeProvider {
    String entityType();

    void requireRead(UUID id);
}

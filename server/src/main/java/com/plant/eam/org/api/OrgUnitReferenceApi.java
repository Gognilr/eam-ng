package com.plant.eam.org.api;

import java.util.UUID;

/** Q-435：内部引用协作；调用方先校验对象范围，在已有写事务内保留组织启用状态。 */
public interface OrgUnitReferenceApi {
    boolean lockActive(UUID organizationId);
}

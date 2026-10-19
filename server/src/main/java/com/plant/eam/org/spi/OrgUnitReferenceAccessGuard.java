package com.plant.eam.org.spi;

import java.util.UUID;

/** Q-495：当前组织查看权限和ORG_UNIT目标READ；成功回执为实际可信操作者。 */
public interface OrgUnitReferenceAccessGuard {
    UUID requireReadable(UUID organizationId);
}

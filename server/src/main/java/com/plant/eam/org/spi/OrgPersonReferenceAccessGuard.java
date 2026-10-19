package com.plant.eam.org.spi;

import java.util.UUID;

/** Q-494：当前人员查看权限与ORG_PERSON对象范围；成功回执为实际可信操作者。 */
public interface OrgPersonReferenceAccessGuard {
    UUID requireReadable(UUID personId);
}

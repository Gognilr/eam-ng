package com.plant.eam.iam.spi;

import java.util.UUID;

/** IAM 的一次性引导扩展点；角色与授权表仅由 authz 提供方处理。 */
public interface InitialAdministratorRoleGrant {
    void grantConfiguredAdministrator(UUID userId);
}

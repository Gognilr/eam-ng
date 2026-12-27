package com.plant.eam.org.api;

import com.plant.eam.common.security.ScopeFilter;
import java.util.Optional;
import java.util.UUID;

/** Q-686：只核对一个工号，不提供人员搜索或资料。 */
public interface OrgVisibleEmployeeApi {
    Optional<UUID> uniqueVisible(String employeeNo, ScopeFilter read, boolean lock);
}

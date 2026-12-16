package com.plant.eam.org.api;

import com.plant.eam.common.security.ScopeFilter;
import java.util.Optional;
import java.util.UUID;

/** T04：属地名称只能定位唯一、启用且当前可引用的组织，不提供名称搜索或候选列表。 */
public interface OrgUnitNameReferenceApi {
    record Match(UUID id, long version) {}

    Optional<Match> uniqueActive(String name, ScopeFilter read, boolean lock);
}

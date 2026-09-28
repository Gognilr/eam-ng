package com.plant.eam.common.security;

import java.util.Set;
import java.util.UUID;

/** User's read or write organization scope for one document type. */
public record ScopeFilter(UUID userId, String docType, Set<UUID> orgIds, boolean allOrganizations) {

    public ScopeFilter {
        orgIds = Set.copyOf(orgIds);
    }

    public boolean includes(UUID organizationId) {
        return allOrganizations || (organizationId != null && orgIds.contains(organizationId));
    }
}

package com.plant.eam.authz.api;

import java.util.Set;
import java.util.UUID;

public record ScopeFilter(
        UUID userId, String docType, Set<UUID> orgIds, boolean allOrganizations) {}

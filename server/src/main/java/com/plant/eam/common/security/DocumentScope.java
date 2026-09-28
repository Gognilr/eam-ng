package com.plant.eam.common.security;

import java.util.Set;
import java.util.UUID;

/** Document ownership fields needed for the shared object-level scope check. */
public record DocumentScope(
        Set<UUID> orgIds,
        String specialtyCode,
        String domainCode,
        boolean organizationScoped,
        boolean specialtyScoped,
        boolean domainScoped) {

    public DocumentScope {
        orgIds = Set.copyOf(orgIds);
    }
}

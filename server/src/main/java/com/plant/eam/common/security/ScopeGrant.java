package com.plant.eam.common.security;

import java.util.Set;
import java.util.UUID;

/** One correlated organization, specialty, and asset-domain grant. */
public record ScopeGrant(
        Set<UUID> orgIds,
        boolean allOrganizations,
        Set<String> specialtyCodes,
        boolean allSpecialties,
        Set<String> domainCodes,
        boolean allDomains) {

    public ScopeGrant {
        orgIds = Set.copyOf(orgIds);
        specialtyCodes = Set.copyOf(specialtyCodes);
        domainCodes = Set.copyOf(domainCodes);
    }

    public boolean includesOrganization(UUID organizationId) {
        return allOrganizations || (organizationId != null && orgIds.contains(organizationId));
    }

    public boolean includesDocument(DocumentScope documentScope) {
        if (documentScope == null) {
            return false;
        }
        boolean organizationMatches =
                allOrganizations
                        || documentScope.organizationScoped()
                                && documentScope.orgIds().stream().anyMatch(orgIds::contains);
        boolean specialtyMatches =
                !documentScope.specialtyScoped()
                        || allSpecialties
                        || documentScope.specialtyCode() != null
                                && specialtyCodes.contains(documentScope.specialtyCode());
        boolean domainMatches =
                !documentScope.domainScoped()
                        || allDomains
                        || documentScope.domainCode() != null
                                && domainCodes.contains(documentScope.domainCode());
        return organizationMatches && specialtyMatches && domainMatches;
    }
}

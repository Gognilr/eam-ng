package com.plant.eam.org.spi;

import java.util.List;
import java.util.UUID;

/** Validates asset locations used by LOCATION-scoped qualifications. */
public interface OrgQualificationLocationGuard {

    boolean allLocationsExist(List<UUID> locationIds);

    /** Resolve active asset location codes without allowing org to read asset tables. */
    default List<UUID> resolveActiveLocationCodes(List<String> locationCodes) {
        return List.of();
    }
}

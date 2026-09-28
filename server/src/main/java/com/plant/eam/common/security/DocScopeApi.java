package com.plant.eam.common.security;

import java.util.Optional;
import java.util.UUID;

/** Module-provided owner organization lookup used for object-level scope checks. */
public interface DocScopeApi {
    String docType();

    Optional<UUID> ownerOrgId(UUID docId);
}

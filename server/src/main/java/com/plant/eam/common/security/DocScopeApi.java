package com.plant.eam.common.security;

import java.util.Optional;
import java.util.UUID;

/** Module-provided ownership lookup used for object-level scope checks. */
public interface DocScopeApi {
    String docType();

    Optional<DocumentScope> scopeOf(UUID docId);
}

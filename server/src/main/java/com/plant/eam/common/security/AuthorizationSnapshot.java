package com.plant.eam.common.security;

import java.util.List;

/** Permissions read from one global authorization version. */
public record AuthorizationSnapshot(long version, List<String> permissions) {
    public AuthorizationSnapshot {
        permissions = List.copyOf(permissions);
    }
}

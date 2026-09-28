package com.plant.eam.authz.api;

import java.time.OffsetDateTime;

/** Published after a permission, role, scope, or participant change. */
public record AuthzChanged(long version, OffsetDateTime changedAt) {}

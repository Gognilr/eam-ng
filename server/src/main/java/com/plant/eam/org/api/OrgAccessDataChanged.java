package com.plant.eam.org.api;

import java.time.OffsetDateTime;
import java.util.UUID;

/** Published when organization, person specialty, or current appointment data changes. */
public record OrgAccessDataChanged(UUID personId, OffsetDateTime changedAt) {}

package com.plant.eam.org.api;

import java.time.OffsetDateTime;
import java.util.UUID;

/** Published after an organization unit is created or changed. */
public record OrgUnitChanged(UUID unitId, String changeType, OffsetDateTime changedAt) {}

package com.plant.eam.org.api;

import java.time.LocalDate;
import java.util.UUID;

/** Published after a person's leave transaction commits. */
public record OrgPersonLeft(UUID personId, UUID orgUnitId, LocalDate leftDate, UUID changedBy) {}

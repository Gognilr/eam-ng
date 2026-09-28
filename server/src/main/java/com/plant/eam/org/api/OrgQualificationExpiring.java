package com.plant.eam.org.api;

import java.time.LocalDate;
import java.util.UUID;

/** Qualification expiry reminder event. */
public record OrgQualificationExpiring(
        UUID qualificationId, UUID personId, String qualificationTypeCode, LocalDate validTo) {}

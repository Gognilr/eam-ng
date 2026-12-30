package com.plant.eam.specialty.api;

import java.time.LocalDate;
import java.util.UUID;

public interface MeterValidityApi {
    record MeterValidity(
            UUID meterId,
            boolean valid,
            String reason,
            LocalDate validFrom,
            LocalDate validUntil,
            String label,
            UUID certificateVersion,
            String certificateNo) {}

    MeterValidity check(UUID meterId, LocalDate onDate);
}

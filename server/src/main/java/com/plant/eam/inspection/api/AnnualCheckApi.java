package com.plant.eam.inspection.api;

import java.time.*;
import java.util.UUID;

public interface AnnualCheckApi {
    UUID issueFor(
            UUID task,
            UUID equipment,
            UUID template,
            UUID classification,
            UUID org,
            OffsetDateTime due,
            UUID op);

    boolean accepted(UUID check, UUID task, UUID equipment, boolean pass);
}

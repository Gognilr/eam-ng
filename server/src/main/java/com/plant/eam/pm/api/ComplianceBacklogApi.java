package com.plant.eam.pm.api;

import java.util.UUID;

public interface ComplianceBacklogApi {
    UUID due(
            UUID task,
            UUID org,
            String specialty,
            String domain,
            UUID unit,
            UUID creator,
            PmModel.Backlog work);
}

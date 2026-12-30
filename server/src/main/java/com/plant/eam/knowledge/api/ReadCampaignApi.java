package com.plant.eam.knowledge.api;

import java.time.LocalDate;
import java.util.UUID;

public interface ReadCampaignApi {
    record Audience(boolean everyone, UUID orgId, UUID postId, String specialty, UUID roleId) {}

    record Start(
            String sourceType,
            UUID sourceId,
            Audience audience,
            LocalDate due,
            boolean mandatory) {}

    UUID start(Start command);
}

package com.plant.eam.integration.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

public record IntegrationReconciliationRecorded(
        UUID runId,
        String integrationCode,
        String status,
        int differenceCount,
        OffsetDateTime recordedAt)
        implements DomainEvent {}

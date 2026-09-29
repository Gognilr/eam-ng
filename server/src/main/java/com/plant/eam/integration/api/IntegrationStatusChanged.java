package com.plant.eam.integration.api;

import com.plant.eam.common.api.DomainEvent;
import java.time.OffsetDateTime;

public record IntegrationStatusChanged(
        String integrationCode, String previousStatus, String status, OffsetDateTime changedAt)
        implements DomainEvent {}

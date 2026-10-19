package com.plant.eam.demo.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record DemoRequestRow(
        UUID id,
        String title,
        UUID ownerOrgId,
        String status,
        OffsetDateTime createdAt,
        long version) {}

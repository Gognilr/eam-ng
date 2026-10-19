package com.plant.eam.audit.api;

import java.time.LocalDate;
import java.time.OffsetDateTime;

public record AuditDigestView(
        LocalDate day, int recordCount, String lastHash, OffsetDateTime createdAt) {}

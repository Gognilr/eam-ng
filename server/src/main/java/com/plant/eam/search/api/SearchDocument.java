package com.plant.eam.search.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record SearchDocument(
        String docType,
        UUID docId,
        String title,
        String body,
        UUID ownerOrgId,
        String specialtyCode,
        String domainCode,
        String visibility,
        OffsetDateTime sourceUpdatedAt) {}

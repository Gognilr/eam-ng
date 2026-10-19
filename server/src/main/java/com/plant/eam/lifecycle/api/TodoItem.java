package com.plant.eam.lifecycle.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record TodoItem(
        String docType,
        UUID docId,
        String docNo,
        String title,
        String todoType,
        OffsetDateTime dueAt,
        String route) {}

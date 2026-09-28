package com.plant.eam.attr.api;

import java.util.List;
import java.util.UUID;

public record AttrMigrationStatus(
        UUID id,
        UUID templateId,
        UUID fromVersionId,
        UUID toVersionId,
        String status,
        Integer affectedCount,
        Integer doneCount,
        List<AttrMigrationExample> examples,
        String errorSummary,
        long version) {
    public AttrMigrationStatus {
        examples = List.copyOf(examples);
    }
}

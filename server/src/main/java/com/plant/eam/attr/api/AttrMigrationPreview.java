package com.plant.eam.attr.api;

import java.util.List;
import java.util.UUID;

public record AttrMigrationPreview(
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
    public AttrMigrationPreview {
        examples = List.copyOf(examples);
    }
}

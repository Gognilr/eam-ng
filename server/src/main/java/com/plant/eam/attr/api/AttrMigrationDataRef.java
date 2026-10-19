package com.plant.eam.attr.api;

import java.util.UUID;

public record AttrMigrationDataRef(
        UUID templateId,
        UUID fromVersionId,
        UUID toVersionId,
        String targetRef,
        String fromField,
        String toField,
        String fieldType,
        UUID migrationId,
        UUID actorId,
        Integer affectedCount,
        String fromDefinitionHash,
        String toDefinitionHash) {}

package com.plant.eam.attr.app;

import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class AttrMigrationWorker {

    private final AttrMigrationService migrationService;

    AttrMigrationWorker(AttrMigrationService migrationService) {
        this.migrationService = migrationService;
    }

    void perform(UUID migrationId) {
        try {
            migrationService.perform(migrationId);
        } catch (RuntimeException exception) {
            migrationService.fail(migrationId);
        }
    }
}

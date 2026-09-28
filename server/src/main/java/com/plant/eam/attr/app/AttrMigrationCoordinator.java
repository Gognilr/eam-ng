package com.plant.eam.attr.app;

import com.plant.eam.attr.api.AttrMigrationAccepted;
import com.plant.eam.attr.api.AttrMigrationPreview;
import com.plant.eam.attr.api.AttrMigrationStatus;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

@Service
public class AttrMigrationCoordinator {

    private final AttrMigrationService migrationService;
    private final AttrMigrationWorker migrationWorker;
    private final AsyncTaskExecutor taskExecutor;

    public AttrMigrationCoordinator(
            AttrMigrationService migrationService,
            AttrMigrationWorker migrationWorker,
            @Qualifier("applicationTaskExecutor") AsyncTaskExecutor taskExecutor) {
        this.migrationService = migrationService;
        this.migrationWorker = migrationWorker;
        this.taskExecutor = taskExecutor;
    }

    public AttrMigrationPreview preview(
            UUID templateId, UUID fromVersionId, UUID toVersionId, JsonNode mapping) {
        return migrationService.preview(templateId, fromVersionId, toVersionId, mapping);
    }

    public AttrMigrationAccepted run(UUID migrationId) {
        AttrMigrationAccepted accepted = migrationService.markRunning(migrationId);
        try {
            taskExecutor.execute(() -> migrationWorker.perform(accepted.id()));
            return accepted;
        } catch (TaskRejectedException exception) {
            migrationService.fail(migrationId);
            return new AttrMigrationAccepted(migrationId, "FAILED");
        }
    }

    public AttrMigrationStatus status(UUID migrationId) {
        return migrationService.status(migrationId);
    }
}

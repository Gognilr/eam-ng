package com.plant.eam.attr.app;

import com.plant.eam.attr.api.AttrMigrationAccepted;
import com.plant.eam.attr.api.AttrMigrationPreview;
import com.plant.eam.attr.api.AttrMigrationStatus;
import com.plant.eam.attr.domain.AttrErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.MaintenanceGate;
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
    private final MaintenanceGate maintenanceGate;

    public AttrMigrationCoordinator(
            AttrMigrationService migrationService,
            AttrMigrationWorker migrationWorker,
            @Qualifier("applicationTaskExecutor") AsyncTaskExecutor taskExecutor,
            MaintenanceGate maintenanceGate) {
        this.migrationService = migrationService;
        this.migrationWorker = migrationWorker;
        this.taskExecutor = taskExecutor;
        this.maintenanceGate = maintenanceGate;
    }

    public AttrMigrationPreview preview(
            UUID templateId, UUID fromVersionId, UUID toVersionId, JsonNode mapping) {
        return migrationService.preview(templateId, fromVersionId, toVersionId, mapping);
    }

    public AttrMigrationAccepted run(UUID migrationId) {
        // Q-404：原状态变更、排队和真实迁移均纳入维护排空。
        var admission = maintenanceGate.tryAcquireWrite();
        if (admission == null) throw new BizException(AttrErrors.MAINTENANCE_LOCKED);
        boolean submitted = false;
        try {
            AttrMigrationAccepted accepted = migrationService.markRunning(migrationId);
            try {
                taskExecutor.execute(
                        () -> {
                            try {
                                migrationWorker.perform(accepted.id());
                            } finally {
                                admission.close();
                            }
                        });
                submitted = true;
                return accepted;
            } catch (TaskRejectedException exception) {
                migrationService.fail(migrationId);
                return new AttrMigrationAccepted(migrationId, "FAILED");
            }
        } finally {
            if (!submitted) admission.close();
        }
    }

    public AttrMigrationStatus status(UUID migrationId) {
        return migrationService.status(migrationId);
    }
}

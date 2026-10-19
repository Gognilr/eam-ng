package com.plant.eam.file.app;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class FileSchedulerConfiguration {

    @Bean
    RecurringTask<Void> fileArchiveProcessTask(FileArchiveService service) {
        return Tasks.recurring("file.archive-process", Schedules.fixedDelay(Duration.ofSeconds(5)))
                .execute((instance, context) -> service.processPending());
    }

    @Bean
    RecurringTask<Void> fileUploadExpiryTask(FileMaintenanceService service) {
        return Tasks.recurring("file.upload-expiry", Schedules.fixedDelay(Duration.ofHours(1)))
                .execute((instance, context) -> service.expireUploads());
    }

    @Bean
    RecurringTask<Void> fileTemporaryObjectExpiryTask(FileMaintenanceService service) {
        return Tasks.recurring(
                        "file.temporary-object-expiry", Schedules.fixedDelay(Duration.ofHours(1)))
                .execute((instance, context) -> service.expireTemporaryFiles());
    }
}

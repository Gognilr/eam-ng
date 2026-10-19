package com.plant.eam.ops.app;

import com.github.kagkarlsson.scheduler.task.helper.*;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;

@Configuration
class OpsSchedulerConfiguration {
    @Bean
    RecurringTask<Void> backupStatusScan(ObjectProvider<BackupStatusService> service) {
        return Tasks.recurring(
                        "ops.backup-status-scan", Schedules.fixedDelay(Duration.ofMinutes(10)))
                .execute((instance, context) -> service.getObject().scan());
    }

    @Bean
    RecurringTask<Void> healthStatusScan(ObjectProvider<HealthMonitorStatusService> service) {
        return Tasks.recurring(
                        "ops.health-status-scan", Schedules.fixedDelay(Duration.ofMinutes(5)))
                .execute((instance, context) -> service.getObject().scan());
    }

    @Bean
    RecurringTask<Void> storageCapacityScan(ObjectProvider<StorageCapacityMonitorService> service) {
        return Tasks.recurring(
                        "ops.storage-capacity-scan", Schedules.fixedDelay(Duration.ofHours(1)))
                .execute((instance, context) -> service.getObject().scan());
    }

    @Bean
    RecurringTask<Void> certificateExpiryScan(
            ObjectProvider<CertificateExpiryMonitorService> service) {
        return Tasks.recurring(
                        "ops.certificate-expiry-scan", Schedules.fixedDelay(Duration.ofDays(1)))
                .execute((instance, context) -> service.getObject().scan());
    }

    @Bean
    RecurringTask<Void> timeOffsetScan(ObjectProvider<TimeOffsetMonitorService> service) {
        return Tasks.recurring("ops.time-offset-scan", Schedules.fixedDelay(Duration.ofMinutes(5)))
                .execute((instance, context) -> service.getObject().scan());
    }

    @Bean
    RecurringTask<Void> nasCapacityScan(ObjectProvider<NasCapacityMonitorService> service) {
        return Tasks.recurring("ops.nas-capacity-scan", Schedules.fixedDelay(Duration.ofMinutes(5)))
                .execute((instance, context) -> service.getObject().scan());
    }

    @Bean
    RecurringTask<Void> remoteHostScan(ObjectProvider<RemoteHostMonitorService> service) {
        return Tasks.recurring("ops.remote-host-scan", Schedules.fixedDelay(Duration.ofMinutes(5)))
                .execute((instance, context) -> service.getObject().scan());
    }
}

package com.plant.eam.schedule.app;

import com.github.kagkarlsson.scheduler.Scheduler;
import com.plant.eam.common.security.MaintenanceGate;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

@Component
public class ScheduleMaintenanceRecovery {

    private final Scheduler scheduler;
    private final MaintenanceGate maintenanceGate;

    ScheduleMaintenanceRecovery(Scheduler scheduler, MaintenanceGate maintenanceGate) {
        this.scheduler = scheduler;
        this.maintenanceGate = maintenanceGate;
    }

    @PostConstruct
    void restorePause() {
        if (!maintenanceGate.isOpen()) scheduler.pause();
    }
}

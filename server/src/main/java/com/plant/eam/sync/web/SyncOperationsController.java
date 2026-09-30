package com.plant.eam.sync.web;

import com.plant.eam.sync.app.SyncContracts.OperationLogView;
import com.plant.eam.sync.app.SyncService;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/sync/devices")
public class SyncOperationsController {

    private final SyncService sync;

    public SyncOperationsController(SyncService sync) {
        this.sync = sync;
    }

    @GetMapping("/{id}/ops")
    @PreAuthorize("hasAuthority('ops:device:manage')")
    @Schema(name = "SyncDeviceOperationLog")
    public List<OperationLogView> operations(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "100") @Min(1) @Max(200) int limit) {
        return sync.operationsForDevice(id, limit);
    }
}

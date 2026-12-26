package com.plant.eam.sync.web;

import com.plant.eam.sync.app.SyncContracts.DeviceStatusCommand;
import com.plant.eam.sync.app.SyncContracts.LocalVersion;
import com.plant.eam.sync.app.SyncContracts.PullCommand;
import com.plant.eam.sync.app.SyncContracts.PushCommand;
import com.plant.eam.sync.app.SyncService;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/mapi/v1/sync")
public class MobileSyncController {

    private final SyncService sync;

    public MobileSyncController(SyncService sync) {
        this.sync = sync;
    }

    @PostMapping("/pull")
    public com.plant.eam.sync.app.SyncContracts.PullResult pull(
            @Valid @RequestBody PullRequest request) {
        return sync.pull(
                new PullCommand(
                        request.appVersion(),
                        request.incremental(),
                        request.windowed() == null
                                ? null
                                : request.windowed().entrySet().stream()
                                        .collect(
                                                java.util.stream.Collectors.toMap(
                                                        Map.Entry::getKey,
                                                        entry ->
                                                                entry.getValue().stream()
                                                                        .map(
                                                                                item ->
                                                                                        new LocalVersion(
                                                                                                item
                                                                                                        .id(),
                                                                                                item
                                                                                                        .version()))
                                                                        .toList())),
                        request.datasets()));
    }

    @PostMapping("/push")
    public com.plant.eam.sync.app.SyncContracts.PushResult push(
            @Valid @RequestBody PushRequest request) {
        SyncService.requireReceiptVersion(request.receiptVersion());
        return sync.push(
                new PushCommand(
                        request.ops().stream().map(SyncOperationRequestParser::parse).toList()));
    }

    @PostMapping("/status")
    public ResponseEntity<Void> status(@Valid @RequestBody DeviceStatusRequest request) {
        sync.updateStatus(
                new DeviceStatusCommand(
                        request.pendingOps(),
                        request.pendingFiles(),
                        request.conflicts(),
                        request.appVersion()));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/full-reset")
    public ResponseEntity<Void> fullReset() {
        sync.requestFullReset();
        return ResponseEntity.noContent().build();
    }

    @Schema(name = "SyncPullRequest")
    public record PullRequest(
            @NotBlank @Pattern(regexp = "[0-9]+\\.[0-9]+\\.[0-9]+") String appVersion,
            Map<String, @Min(0) Long> incremental,
            Map<String, List<@Valid LocalItemRequest>> windowed,
            Set<@NotBlank String> datasets) {}

    @Schema(name = "SyncWindowedLocalItem")
    public record LocalItemRequest(@NotNull UUID id, @Min(0) long version) {}

    @Schema(name = "SyncPushRequest")
    public record PushRequest(
            @NotNull @Size(max = 50) List<@NotNull JsonNode> ops,
            @Schema(
                            description = "回执协议版本，3 表示识别原终态及 PENDING_REVIEW。旧客户端升级后再提交",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    Integer receiptVersion) {}

    @Schema(name = "SyncDeviceStatusRequest")
    public record DeviceStatusRequest(
            @Min(0) int pendingOps,
            @Min(0) int pendingFiles,
            @Min(0) int conflicts,
            @NotBlank @Pattern(regexp = "[0-9]+\\.[0-9]+\\.[0-9]+") String appVersion) {}
}

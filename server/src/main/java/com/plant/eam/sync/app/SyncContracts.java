package com.plant.eam.sync.app;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Internal sync application commands and results, independent of the HTTP representation. */
public final class SyncContracts {

    private SyncContracts() {}

    public record PullCommand(
            String appVersion,
            Map<String, Long> incremental,
            Map<String, List<LocalVersion>> windowed,
            Set<String> datasets) {
        public PullCommand {
            incremental = incremental == null ? Map.of() : Map.copyOf(incremental);
            windowed = windowed == null ? Map.of() : Map.copyOf(windowed);
            datasets = datasets == null ? null : Set.copyOf(datasets);
        }
    }

    public record LocalVersion(UUID id, long version) {}

    public record DatasetResult(
            String code, List<DatasetRow> rows, List<UUID> deletes, Long cursor, boolean hasMore) {
        public DatasetResult {
            rows = List.copyOf(rows);
            deletes = List.copyOf(deletes);
        }
    }

    public record DatasetRow(UUID id, long version, long syncSeq, Map<String, Object> fields) {
        public DatasetRow {
            fields = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(fields));
        }
    }

    public record PullResult(
            OffsetDateTime serverTime,
            String minAppVersion,
            Map<String, Boolean> modules,
            List<String> permissions,
            List<com.plant.eam.iam.api.MobileIdentityApi.OfflineCredential> credentials,
            OffsetDateTime credentialsValidUntil,
            Long sharedSessionIdleSeconds,
            List<DatasetResult> datasets) {
        public PullResult {
            modules = Map.copyOf(modules);
            permissions = List.copyOf(permissions);
            credentials = List.copyOf(credentials);
            datasets = List.copyOf(datasets);
        }
    }

    public record PushCommand(List<OperationCommand> operations) {
        public PushCommand {
            operations = List.copyOf(operations);
        }
    }

    public record OperationCommand(
            UUID opId,
            long sequence,
            String operationCode,
            UUID entityId,
            JsonNode payload,
            List<UUID> fileIds,
            OffsetDateTime deviceTime) {
        public OperationCommand {
            payload = payload == null ? null : payload.deepCopy();
            fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
        }
    }

    public record OperationResult(
            String opId,
            @io.swagger.v3.oas.annotations.media.Schema(
                            description =
                                    "APPLIED、REJECTED、RETRY、DUPLICATE 或 PENDING_REVIEW（保留资料，禁止自动重发）")
                    String status,
            String code,
            String message,
            @io.swagger.v3.oas.annotations.media.Schema(
                            description = "重复操作的可核实原终态 APPLIED 或 REJECTED，其他值和缺失均保留待核对记录")
                    String originalStatus) {
        public OperationResult(String opId, String status, String code, String message) {
            this(opId, status, code, message, null);
        }
    }

    public record PushResult(List<OperationResult> results) {
        public PushResult {
            results = List.copyOf(results);
        }
    }

    public record DeviceStatusCommand(
            int pendingOps, int pendingFiles, int conflicts, String appVersion) {}

    public record OperationLogView(
            UUID opId,
            UUID userId,
            String opType,
            UUID entityId,
            long deviceSequence,
            String authMethod,
            OffsetDateTime deviceTime,
            OffsetDateTime receivedAt,
            String status,
            String code,
            String message,
            boolean timeSuspect) {}
}

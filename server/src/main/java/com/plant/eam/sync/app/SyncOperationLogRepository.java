package com.plant.eam.sync.app;

import com.plant.eam.common.Ids;
import com.plant.eam.sync.app.SyncContracts.OperationCommand;
import com.plant.eam.sync.app.SyncContracts.OperationLogView;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCallback;
import org.springframework.stereotype.Repository;

@Repository
class SyncOperationLogRepository {

    private final JdbcTemplate jdbc;
    private final Ids ids;

    SyncOperationLogRepository(JdbcTemplate jdbc, Ids ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    void lock(UUID opId) {
        jdbc.execute(
                "select pg_advisory_xact_lock(hashtextextended(?, 0))",
                (PreparedStatementCallback<Void>)
                        statement -> {
                            statement.setString(1, opId.toString());
                            statement.execute();
                            return null;
                        });
    }

    Optional<ExistingOperation> existing(UUID opId) {
        return jdbc
                .query(
                        "select device_id, request_sha256, status, code, message from sys.syn_op_log where op_id = ?",
                        (rs, rowNum) ->
                                new ExistingOperation(
                                        rs.getObject("device_id", UUID.class),
                                        rs.getString("request_sha256"),
                                        rs.getString("status"),
                                        rs.getString("code"),
                                        rs.getString("message")),
                        opId)
                .stream()
                .findFirst();
    }

    void insertFinal(
            OperationCommand command,
            UUID deviceId,
            UUID userId,
            String requestSha256,
            String authMethod,
            OffsetDateTime receivedAt,
            boolean timeSuspect,
            String status,
            String code,
            String message) {
        jdbc.update(
                "insert into sys.syn_op_log (op_id, device_id, user_id, request_sha256, op_type, entity_id, device_seq, auth_method, device_time, received_at, status, code, message, time_suspect) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                command.opId(),
                deviceId,
                userId,
                requestSha256,
                command.operationCode(),
                command.entityId(),
                command.sequence(),
                authMethod,
                command.deviceTime(),
                receivedAt,
                status,
                code,
                truncate(message, 300),
                timeSuspect);
    }

    void touchPush(UUID deviceId, OffsetDateTime at) {
        jdbc.update(
                "insert into sys.syn_device_state (device_id, created_at, updated_at, version, last_push_at) values (?, ?, ?, 0, ?) on conflict (device_id) do update set last_push_at = excluded.last_push_at, updated_at = excluded.updated_at, version = sys.syn_device_state.version + 1",
                deviceId,
                at,
                at,
                at);
    }

    void touchPull(
            UUID deviceId, UUID userId, OffsetDateTime at, String cursorsJson, String appVersion) {
        jdbc.update(
                "insert into sys.syn_device_state (device_id, created_at, created_by, updated_at, updated_by, version, last_pull_at, cursors, app_version) values (?, ?, ?, ?, ?, 0, ?, ?::jsonb, ?) on conflict (device_id) do update set last_pull_at = excluded.last_pull_at, cursors = excluded.cursors, app_version = excluded.app_version, updated_at = excluded.updated_at, updated_by = excluded.updated_by, version = sys.syn_device_state.version + 1",
                deviceId,
                at,
                userId,
                at,
                userId,
                at,
                cursorsJson,
                appVersion);
    }

    void updateStatus(
            UUID deviceId,
            UUID userId,
            OffsetDateTime at,
            int pendingOps,
            int pendingFiles,
            int conflicts,
            String appVersion) {
        jdbc.update(
                "insert into sys.syn_device_state (device_id, created_at, created_by, updated_at, updated_by, version, pending_ops, pending_files, conflicts, app_version) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?) on conflict (device_id) do update set pending_ops = excluded.pending_ops, pending_files = excluded.pending_files, conflicts = excluded.conflicts, app_version = excluded.app_version, updated_at = excluded.updated_at, updated_by = excluded.updated_by, version = sys.syn_device_state.version + 1",
                deviceId,
                at,
                userId,
                at,
                userId,
                pendingOps,
                pendingFiles,
                conflicts,
                appVersion);
    }

    void resetCursors(UUID deviceId, UUID userId, OffsetDateTime at) {
        jdbc.update(
                "insert into sys.syn_device_state (device_id, created_at, created_by, updated_at, updated_by, version, cursors) values (?, ?, ?, ?, ?, 0, null) on conflict (device_id) do update set cursors = null, updated_at = excluded.updated_at, updated_by = excluded.updated_by, version = sys.syn_device_state.version + 1",
                deviceId,
                at,
                userId,
                at,
                userId);
    }

    int deleteOldTombstones(OffsetDateTime cutoff) {
        return jdbc.update("delete from sys.syn_tombstone where created_at < ?", cutoff);
    }

    long lockAndReadSyncSequenceHighWatermark() {
        jdbc.execute(
                "select pg_advisory_xact_lock(hashtextextended('sys.sync_seq', 0))",
                (PreparedStatementCallback<Void>)
                        statement -> {
                            statement.execute();
                            return null;
                        });
        Long highWatermark =
                jdbc.queryForObject(
                        "select case when is_called then last_value else 0 end from sys.sync_seq",
                        Long.class);
        if (highWatermark == null || highWatermark < 0) {
            throw new IllegalStateException("全局同步序列水位无效");
        }
        return highWatermark;
    }

    List<SyncDatasetPageMerger.Tombstone> tombstones(
            String datasetCode, long afterCursor, long highWatermark, int limit) {
        return jdbc.query(
                "select entity_id, sync_seq from sys.syn_tombstone where dataset_code = ? and sync_seq > ? and sync_seq <= ? order by sync_seq limit ?",
                (rs, rowNum) ->
                        new SyncDatasetPageMerger.Tombstone(
                                rs.getObject("entity_id", UUID.class), rs.getLong("sync_seq")),
                datasetCode,
                afterCursor,
                highWatermark,
                limit);
    }

    List<OperationLogView> byDevice(UUID deviceId, int limit) {
        return jdbc.query(
                "select op_id, user_id, op_type, entity_id, device_seq, auth_method, device_time, received_at, status, code, message, time_suspect from sys.syn_op_log where device_id = ? order by received_at desc, op_id desc limit ?",
                (rs, rowNum) ->
                        new OperationLogView(
                                rs.getObject("op_id", UUID.class),
                                rs.getObject("user_id", UUID.class),
                                rs.getString("op_type"),
                                rs.getObject("entity_id", UUID.class),
                                rs.getLong("device_seq"),
                                rs.getString("auth_method"),
                                rs.getObject("device_time", OffsetDateTime.class),
                                rs.getObject("received_at", OffsetDateTime.class),
                                rs.getString("status"),
                                rs.getString("code"),
                                rs.getString("message"),
                                rs.getBoolean("time_suspect")),
                deviceId,
                limit);
    }

    private static String truncate(String value, int maxCodePoints) {
        if (value == null) return null;
        int count = value.codePointCount(0, value.length());
        if (count <= maxCodePoints) return value;
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints));
    }

    record ExistingOperation(
            UUID deviceId, String requestSha256, String status, String code, String message) {}
}

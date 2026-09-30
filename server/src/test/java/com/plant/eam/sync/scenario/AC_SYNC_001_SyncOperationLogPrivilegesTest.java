package com.plant.eam.sync.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class AC_SYNC_001_SyncOperationLogPrivilegesTest {

    @Test
    @DisplayName("AC-SYNC-001 syn_op_log 只允许读取和登记不可变最终结果")
    void runtimeRoleCanReadAndInsertFinalResultButCannotRewriteOrDeleteIt() throws Exception {
        if (Boolean.getBoolean("eam.test.development-database")) {
            var credentials =
                    new ObjectMapper()
                            .readTree(Path.of("..", ".tools", "dev", "db.local.json").toFile());
            String url = "jdbc:postgresql://127.0.0.1:" + credentials.get("port").asInt() + "/eam";
            Flyway.configure()
                    .dataSource(url, "eam_owner", credentials.get("eam_owner").asText())
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
            try (Connection runtime =
                    DriverManager.getConnection(
                            url, "eam_app", credentials.get("eam_app").asText())) {
                verifyRuntimePrivileges(runtime);
            }
            return;
        }

        try (EmbeddedPostgres postgres = EmbeddedPostgres.builder().setPort(0).start()) {
            try (Connection owner = postgres.getPostgresDatabase().getConnection();
                    var statement = owner.createStatement()) {
                statement.execute(
                        "create role eam_app nologin nosuperuser nocreatedb nocreaterole noinherit");
                statement.execute(
                        "alter default privileges grant select, insert, update, delete on tables to eam_app");
                statement.execute(
                        "alter default privileges grant usage, select on sequences to eam_app");
            }
            Flyway.configure()
                    .dataSource(postgres.getPostgresDatabase())
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
            try (Connection runtime = postgres.getPostgresDatabase().getConnection();
                    var statement = runtime.createStatement()) {
                statement.execute("grant usage on schema sys to eam_app");
                statement.execute("set role eam_app");
                verifyRuntimePrivileges(runtime);
            }
        }
    }

    private void verifyRuntimePrivileges(Connection runtime) throws SQLException {
        runtime.setAutoCommit(false);
        try (var statement = runtime.createStatement()) {
            try (var rows =
                    statement.executeQuery(
                            "select current_user, rolsuper from pg_roles where rolname = current_user")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo("eam_app");
                assertThat(rows.getBoolean(2)).isFalse();
            }

            UUID operationId = UUID.randomUUID();
            UUID deviceId = UUID.randomUUID();
            UUID orgId = UUID.randomUUID();
            String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            try (var insertType =
                    runtime.prepareStatement(
                            "insert into sys.org_type (code, name) values (?, ?)")) {
                insertType.setString(1, "AC_SYNC_001_" + suffix);
                insertType.setString(2, "同步权限测试类型");
                assertThat(insertType.executeUpdate()).isEqualTo(1);
            }
            try (var insertOrg =
                    runtime.prepareStatement(
                            "insert into sys.org_unit (id, path, depth, code, name, type_code) values (?, ?, 0, ?, ?, ?)")) {
                insertOrg.setObject(1, orgId);
                insertOrg.setString(2, "/" + orgId);
                insertOrg.setString(3, "AC_SYNC_001_" + suffix);
                insertOrg.setString(4, "同步权限测试组织");
                insertOrg.setString(5, "AC_SYNC_001_" + suffix);
                assertThat(insertOrg.executeUpdate()).isEqualTo(1);
            }
            try (var insertDevice =
                    runtime.prepareStatement(
                            """
                            insert into sys.iam_device
                                (id, device_no, name, device_kind, mode, owner_org_id, status)
                            values (?, ?, 'AC_SYNC_001 test', 'EX_PAD', 'SHARED', ?, 'ACTIVE')
                            """)) {
                insertDevice.setObject(1, deviceId);
                insertDevice.setString(2, "AC_SYNC_001_" + suffix);
                insertDevice.setObject(3, orgId);
                assertThat(insertDevice.executeUpdate()).isEqualTo(1);
            }

            try (var insert =
                    runtime.prepareStatement(
                            """
                            insert into sys.syn_op_log
                                (op_id, device_id, request_sha256, op_type, device_seq,
                                 auth_method, device_time, status)
                            values (?, ?, ?, 'AC_SYNC_001.test', 1, 'ONLINE', current_timestamp,
                                    'APPLIED')
                            """)) {
                insert.setObject(1, operationId);
                insert.setObject(2, deviceId);
                insert.setString(3, "a".repeat(64));
                assertThat(insert.executeUpdate()).isEqualTo(1);
            }

            try (var read =
                    runtime.prepareStatement("select status from sys.syn_op_log where op_id = ?")) {
                read.setObject(1, operationId);
                try (var rows = read.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString("status")).isEqualTo("APPLIED");
                }
            }

            var savepoint = runtime.setSavepoint();
            try (var update =
                    runtime.prepareStatement(
                            "update sys.syn_op_log set message = 'tampered' where op_id = ?")) {
                update.setObject(1, operationId);
                assertInsufficientPrivilege(update::executeUpdate);
            }
            runtime.rollback(savepoint);

            savepoint = runtime.setSavepoint();
            try (var delete =
                    runtime.prepareStatement("delete from sys.syn_op_log where op_id = ?")) {
                delete.setObject(1, operationId);
                assertInsufficientPrivilege(delete::executeUpdate);
            }
            runtime.rollback(savepoint);

            savepoint = runtime.setSavepoint();
            assertInsufficientPrivilege(() -> statement.executeUpdate("truncate sys.syn_op_log"));
            runtime.rollback(savepoint);
        } finally {
            runtime.rollback();
        }
    }

    private void assertInsufficientPrivilege(
            org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action)
                .isInstanceOf(SQLException.class)
                .satisfies(
                        error ->
                                assertThat(((SQLException) error).getSQLState())
                                        .isEqualTo("42501"));
    }
}

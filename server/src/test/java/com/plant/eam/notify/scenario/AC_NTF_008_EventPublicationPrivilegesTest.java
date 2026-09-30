package com.plant.eam.notify.scenario;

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

class AC_NTF_008_EventPublicationPrivilegesTest {
    @Test
    @DisplayName("AC-NTF-008 事件表由迁移管理且运行账号只能登记和更新状态")
    void runtimeRoleCanPersistEventStateWithoutDdlOrDeletion() throws Exception {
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
                        "alter default privileges grant select, insert, update, delete, truncate on tables to eam_app");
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

            UUID id = UUID.randomUUID();
            try (var insert =
                    runtime.prepareStatement(
                            """
                            insert into sys.event_publication
                                (id, listener_id, event_type, serialized_event, publication_date,
                                 status, completion_attempts)
                            values (?, 'test-listener', 'AC_NTF_008', ?, current_timestamp,
                                    'PUBLISHED', 0)
                            """)) {
                insert.setObject(1, id);
                insert.setString(2, "{\"event\":\"test-only\"}");
                assertThat(insert.executeUpdate()).isEqualTo(1);
            }

            try (var complete =
                    runtime.prepareStatement(
                            """
                            update sys.event_publication
                            set status = 'COMPLETED', completion_date = current_timestamp
                            where id = ?
                            """)) {
                complete.setObject(1, id);
                assertThat(complete.executeUpdate()).isEqualTo(1);
            }

            try (var read =
                    runtime.prepareStatement(
                            "select status, serialized_event from sys.event_publication where id = ?")) {
                read.setObject(1, id);
                try (var rows = read.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString("status")).isEqualTo("COMPLETED");
                    assertThat(rows.getString("serialized_event"))
                            .isEqualTo("{\"event\":\"test-only\"}");
                }
            }

            var savepoint = runtime.setSavepoint();
            try (var tamper =
                    runtime.prepareStatement(
                            "update sys.event_publication set serialized_event = 'tampered' where id = ?")) {
                tamper.setObject(1, id);
                assertInsufficientPrivilege(tamper::executeUpdate);
            }
            runtime.rollback(savepoint);

            savepoint = runtime.setSavepoint();
            assertInsufficientPrivilege(
                    () -> statement.executeUpdate("delete from sys.event_publication"));
            runtime.rollback(savepoint);

            savepoint = runtime.setSavepoint();
            assertInsufficientPrivilege(
                    () -> statement.executeUpdate("truncate sys.event_publication"));
            runtime.rollback(savepoint);

            savepoint = runtime.setSavepoint();
            assertInsufficientPrivilege(
                    () ->
                            statement.executeUpdate(
                                    "create table sys.ac_ntf_008_forbidden (id integer)"));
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

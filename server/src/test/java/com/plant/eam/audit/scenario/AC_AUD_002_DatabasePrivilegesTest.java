package com.plant.eam.audit.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class AC_AUD_002_DatabasePrivilegesTest {
    @Test
    @DisplayName("AC-AUD-002 实际应用角色不能删除、清空或改正文；只允许追加和封存三列")
    void runtimeRoleHasOnlyAppendAndSealPrivileges() throws Exception {
        if (Boolean.getBoolean("eam.test.development-database")) {
            var credentials =
                    new ObjectMapper()
                            .readTree(Path.of("..", ".tools", "dev", "db.local.json").toFile());
            String url = "jdbc:postgresql://127.0.0.1:" + credentials.get("port").asInt() + "/eam";
            try (Connection owner =
                            DriverManager.getConnection(
                                    url, "eam_owner", credentials.get("eam_owner").asText());
                    var statement = owner.createStatement()) {
                try (var rows =
                        statement.executeQuery(
                                "select current_user, rolsuper from pg_roles where rolname = current_user")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString(1)).isEqualTo("eam_owner");
                    assertThat(rows.getBoolean(2)).isFalse();
                }
                try (var rows =
                        statement.executeQuery(
                                "select pg_get_userbyid(datdba) from pg_database where datname=current_database()")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString(1)).isEqualTo("eam_owner");
                }
                assertEmptyDevelopmentAuditTables(owner);
            }
            Flyway.configure()
                    .dataSource(url, "eam_owner", credentials.get("eam_owner").asText())
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
            try (Connection runtime =
                    DriverManager.getConnection(
                            url, "eam_app", credentials.get("eam_app").asText())) {
                verifyPrivileges(runtime);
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
                verifyPrivileges(runtime);
            }
        }
    }

    private void assertEmptyDevelopmentAuditTables(Connection owner) throws SQLException {
        var queries =
                java.util.Map.of(
                        "sys.aud_log", "select count(*) from sys.aud_log",
                        "sys.aud_digest", "select count(*) from sys.aud_digest",
                        "sys.aud_signature", "select count(*) from sys.aud_signature",
                        "sys.aud_change_log", "select count(*) from sys.aud_change_log");
        for (var query : queries.entrySet()) {
            try (var exists = owner.prepareStatement("select to_regclass(?)")) {
                exists.setString(1, query.getKey());
                try (var tables = exists.executeQuery()) {
                    tables.next();
                    if (tables.getString(1) == null) continue;
                }
            }
            try (var statement = owner.createStatement();
                    var rows = statement.executeQuery(query.getValue())) {
                rows.next();
                assertThat(rows.getLong(1)).as("专用开发权限验收要求审计表为空；不得改写已有数据").isZero();
            }
        }
    }

    private void verifyPrivileges(Connection runtime) throws SQLException {
        try (var statement = runtime.createStatement()) {
            try (var rows =
                    statement.executeQuery(
                            "select current_user, rolsuper from pg_roles where rolname = current_user")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo("eam_app");
                assertThat(rows.getBoolean(2)).isFalse();
            }
            statement.execute(
                    "insert into sys.aud_log(category, action, module_code, summary) values ('SYSTEM', 'test.insert', 'audit', '测试追加')");
            statement.execute(
                    "update sys.aud_log set prev_hash = null, hash = repeat('a',64), sealed_at = current_timestamp");
            assertThatThrownBy(() -> statement.execute("delete from sys.aud_log"))
                    .isInstanceOf(SQLException.class)
                    .satisfies(
                            error ->
                                    assertThat(((SQLException) error).getSQLState())
                                            .isEqualTo("42501"));
            assertThatThrownBy(() -> statement.execute("delete from sys.aud_log_default"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> statement.execute("truncate sys.aud_log"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> statement.execute("truncate sys.aud_log_default"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> statement.execute("update sys.aud_log set summary = '非法改写'"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(
                            () ->
                                    statement.execute(
                                            "update sys.aud_log_default set summary = '非法改写'"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(
                            () ->
                                    statement.execute(
                                            "update sys.aud_log set logged_at = current_timestamp"))
                    .isInstanceOf(SQLException.class);
            statement.execute(
                    "insert into sys.aud_digest(day, record_count, last_hash) values (date '2026-09-29', 1, repeat('a',64))");
            assertThatThrownBy(
                            () -> statement.execute("update sys.aud_digest set record_count = 0"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> statement.execute("delete from sys.aud_digest"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> statement.execute("truncate sys.aud_digest"))
                    .isInstanceOf(SQLException.class);
            statement.execute(
                    "insert into sys.aud_signature(signer_kind,signer_user_id,signer_name,auth_method,level,doc_type,doc_id,purpose,content_hash,signed_at) values('USER',uuidv7(),'测试签名','PASSWORD','REAUTH','AUD_TEST',uuidv7(),'APPROVE_SIGNED',repeat('b',64),current_timestamp)");
            statement.execute(
                    "insert into sys.aud_change_log(entity_type,entity_id,diff,source,reason) values('audit.test',uuidv7(),'[]'::jsonb,'SYSTEM','权限验收夹具')");
            assertThatThrownBy(() -> statement.execute("delete from sys.aud_signature"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(
                            () ->
                                    statement.execute(
                                            "update sys.aud_signature set statement = '改写' "))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> statement.execute("truncate sys.aud_signature"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> statement.execute("delete from sys.aud_change_log"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(
                            () -> statement.execute("update sys.aud_change_log set reason = '改写' "))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> statement.execute("truncate sys.aud_change_log"))
                    .isInstanceOf(SQLException.class);
        }
    }
}

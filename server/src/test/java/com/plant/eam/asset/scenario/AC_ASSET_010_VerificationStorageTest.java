package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import org.junit.jupiter.api.*;

@DemoIntegrationTest
@DisplayName("AC-ASSET-010 现场核对原件不可覆盖")
class AC_ASSET_010_VerificationStorageTest extends AuthzScenarioSupport {
    @Test
    @DisplayName("空库迁移后应用角色能登记和复核，不能改原件、删除或清表")
    void immutableEvidence() {
        assertThat(
                        authzJdbc.queryForObject(
                                "select to_regclass('asset.verify_record')::text is not null",
                                Boolean.class))
                .as("现场核对需要独立原件，不能把申请或台账当作核对记录")
                .isTrue();
        assertThat(
                        authzJdbc.queryForObject(
                                """
            select has_table_privilege('eam_app','asset.verify_record','INSERT')
            and has_column_privilege('eam_app','asset.verify_record','status','UPDATE')
            and not has_table_privilege('eam_app','asset.verify_record','DELETE,TRUNCATE')
            and not exists(select 1 from information_schema.columns
                where table_schema='asset' and table_name='verify_record'
                and column_name in ('op_id','original','equipment_id','location_id','equipment_version',
                'location_version','installation_id','proposed_changes','verifier_id','verified_at','result')
                and has_column_privilege('eam_app','asset.verify_record',column_name,'UPDATE'))
            """,
                                Boolean.class))
                .isTrue();
    }

    @Test
    @DisplayName("升级保留既有单笔审批与原始材料，应用角色只能新增和复核")
    void upgradesWithExistingApproval() throws Exception {
        try (var pg =
                io.zonky.test.db.postgres.embedded.EmbeddedPostgres.builder().setPort(0).start()) {
            var source = pg.getPostgresDatabase();
            var db = new org.springframework.jdbc.core.JdbcTemplate(source);
            db.execute("create role eam_app nologin nosuperuser nocreatedb nocreaterole noinherit");
            // target 只限制版本脚本。两个历史版本均早于报表模块，使用当时已有的目录。
            String[] historical = {
                "classpath:db/migration/approval",
                "classpath:db/migration/asset",
                "classpath:db/migration/attr",
                "classpath:db/migration/audit",
                "classpath:db/migration/authz",
                "classpath:db/migration/common",
                "classpath:db/migration/config",
                "classpath:db/migration/demo",
                "classpath:db/migration/feature",
                "classpath:db/migration/file",
                "classpath:db/migration/iam",
                "classpath:db/migration/imports",
                "classpath:db/migration/integration",
                "classpath:db/migration/lifecycle",
                "classpath:db/migration/maint",
                "classpath:db/migration/notify",
                "classpath:db/migration/ops",
                "classpath:db/migration/org",
                "classpath:db/migration/print",
                "classpath:db/migration/rule",
                "classpath:db/migration/schedule",
                "classpath:db/migration/search",
                "classpath:db/migration/spare",
                "classpath:db/migration/sync"
            };
            var old =
                    org.flywaydb.core.Flyway.configure()
                            .dataSource(source)
                            .locations(historical)
                            .target("202612271010")
                            .load();
            old.migrate();
            assertThat(
                            db.queryForObject(
                                    "select to_regclass('asset.verify_record') is null",
                                    Boolean.class))
                    .isTrue();
            var review = java.util.UUID.randomUUID();
            db.update(
                    "insert into asset.equipment_review(id,applicant_id,submitted_at,instance_id) values(?,?,?,?)",
                    review,
                    java.util.UUID.randomUUID(),
                    java.time.OffsetDateTime.now(clock),
                    java.util.UUID.randomUUID());
            db.update(
                    "insert into asset.equipment_review_line(id,review_id,origin,snapshot) values(?,?,'SINGLE','{}')",
                    java.util.UUID.randomUUID(),
                    review);
            db.update(
                    "insert into asset.equipment_application(review_id,request_body,reason) values(?,'{}','原单')",
                    review);
            String history =
                    """
                select jsonb_build_array(to_jsonb(r),to_jsonb(l),to_jsonb(a))::text
                from asset.equipment_review r join asset.equipment_review_line l on l.review_id=r.id
                join asset.equipment_application a on a.review_id=r.id where r.id=?
                """;
            var before = db.queryForObject(history, String.class, review);
            var upgrade =
                    org.flywaydb.core.Flyway.configure()
                            .dataSource(source)
                            .locations(historical)
                            .target("202612271205")
                            .load();
            assertThat(upgrade.migrate().migrationsExecuted).isOne();
            upgrade.validate();
            assertThat(db.queryForObject(history, String.class, review)).isEqualTo(before);
            assertThat(db.queryForObject("select to_regnamespace('report') is null", Boolean.class))
                    .isTrue();
            var current =
                    org.flywaydb.core.Flyway.configure()
                            .dataSource(source)
                            .locations("classpath:db/migration")
                            .load();
            current.migrate();
            current.validate();
            assertThat(
                            db.queryForObject(
                                    "select to_regclass('report.v_equipment') is not null and to_regclass('report.v_equipment_attr') is not null",
                                    Boolean.class))
                    .isTrue();
            assertThat(db.queryForObject(history, String.class, review)).isEqualTo(before);
            try (var connection = source.getConnection();
                    var statement = connection.createStatement()) {
                statement.execute("set role eam_app");
                try (var r = statement.executeQuery("select count(*) from asset.verify_record")) {
                    assertThat(r.next()).isTrue();
                    assertThat(r.getLong(1)).isZero();
                }
                org.assertj.core.api.Assertions.assertThatThrownBy(
                                () ->
                                        statement.executeUpdate(
                                                "update asset.verify_record set original='{}' where false"))
                        .isInstanceOfSatisfying(
                                java.sql.SQLException.class,
                                e -> assertThat(e.getSQLState()).isEqualTo("42501"));
            }
        }
    }
}

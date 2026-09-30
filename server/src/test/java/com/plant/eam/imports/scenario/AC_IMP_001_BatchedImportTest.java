package com.plant.eam.imports.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.imports.*;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.imports.app.ImportService;
import com.plant.eam.imports.app.ImportWorkbook;
import com.plant.eam.support.*;
import java.io.*;
import java.time.Duration;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.context.*;

@DemoIntegrationTest
@Import(AC_IMP_001_BatchedImportTest.Definition.class)
class AC_IMP_001_BatchedImportTest extends DemoScenarioSupport {
    @Autowired ImportService imports;
    @Autowired ImportWorkbook workbooks;
    @Autowired FileApi files;
    static final List<ImportColumn> COLUMNS =
            List.of(
                    new ImportColumn(
                            "fixtureKey",
                            "受控示例键",
                            ImportValueType.CODE,
                            true,
                            null,
                            null,
                            "示例唯一键"));

    @Test
    @DisplayName("AC-IMP-001 受控定义预校验及导入 1 万行少于 5 分钟，重复文件不重复新增；不代表真实设备模块")
    void tenThousandRowsAreIdempotent() throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            byte[] source = source("normal", 10000);
            long start = System.nanoTime();
            var first = create(source);
            assertThat(first.totalRows()).isEqualTo(10000);
            assertThat(first.errorRows()).isZero();
            assertThat(first.preview()).hasSize(100);
            var done = imports.confirm(first.id(), first.version());
            assertThat(done.status()).isEqualTo("DONE");
            assertThat(done.createdRows()).isEqualTo(10000);
            assertThat(Duration.ofNanos(System.nanoTime() - start))
                    .isLessThan(Duration.ofMinutes(5));
            var repeated = create(source);
            assertThat(imports.confirm(repeated.id(), repeated.version()).updatedRows())
                    .isEqualTo(10000);
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.controlled_import_fixture where fixture_key like 'normal-%'",
                                    Integer.class))
                    .isEqualTo(10000);
            assertThatThrownBy(() -> imports.confirm(first.id(), first.version()))
                    .hasMessageContaining("状态");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    @DisplayName("AC-IMP-001 第二批失败只回滚该批，保留首批 500 行且不自动重试；其他用户读取返回 404")
    void failedBatchRollsBackAndOwnershipIsEnforced() throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            var job = create(source("fail", 600));
            var failed = imports.confirm(job.id(), job.version());
            assertThat(failed.status()).isEqualTo("FAILED");
            assertThat(failed.createdRows()).isEqualTo(500);
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.controlled_import_fixture where fixture_key like 'fail-%'",
                                    Integer.class))
                    .isEqualTo(500);
            assertThatThrownBy(() -> imports.confirm(job.id(), failed.version()))
                    .hasMessageContaining("状态");
            var other = login(users.approverUsername(), users.approverPassword());
            SecurityContextHolder.setContext(
                    (SecurityContext) other.getAttribute("SPRING_SECURITY_CONTEXT"));
            assertThatThrownBy(() -> imports.job(job.id())).hasMessageContaining("不存在");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private com.plant.eam.imports.api.ImportJobView create(byte[] source) {
        var file =
                files.upload(
                        new MockMultipartFile(
                                "file",
                                "controlled.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                source),
                        "IMPORT");
        return imports.create("CONTROLLED_IMPORT", Map.of(), file.id(), List.of());
    }

    @Test
    @DisplayName("AC-IMP-002 实际导入任务 30 行错误生成可下载原因文件，不能确认且不写业务行")
    void validationErrorsPreventWritesAndProduceDownload() throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            var job = create(source("bad", 30));
            assertThat(job.errorRows()).isEqualTo(30);
            assertThat(job.availableActions()).isEmpty();
            assertThatThrownBy(() -> imports.confirm(job.id(), job.version()))
                    .hasMessageContaining("状态");
            try (var result =
                    new XSSFWorkbook(
                            new ByteArrayInputStream(imports.errors(job.id()).content()))) {
                for (int row = 2; row < 32; row++)
                    assertThat(result.getSheetAt(0).getRow(row).getCell(1).getStringCellValue())
                            .contains("受控校验失败");
            }
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.controlled_import_fixture where fixture_key like 'bad-%'",
                                    Integer.class))
                    .isZero();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private byte[] source(String prefix, int rows) throws Exception {
        try (var book =
                        new XSSFWorkbook(
                                new ByteArrayInputStream(workbooks.template(COLUMNS, Map.of())));
                var out = new ByteArrayOutputStream()) {
            for (int i = 0; i < rows; i++)
                book.getSheetAt(0).createRow(i + 2).createCell(0).setCellValue(prefix + "-" + i);
            book.write(out);
            return out.toByteArray();
        }
    }

    @TestConfiguration
    static class Definition {
        @Bean
        ImportDef controlledImport(JdbcTemplate jdbc) {
            jdbc.execute(
                    "create table if not exists sys.controlled_import_fixture (id uuid primary key default uuidv7(), fixture_key text unique not null)");
            return new ImportDef() {
                public String code() {
                    return "CONTROLLED_IMPORT";
                }

                public String name() {
                    return "受控示例导入";
                }

                public List<ImportParam> params() {
                    return List.of();
                }

                public List<ImportColumn> columns(Map<String, Object> params) {
                    return COLUMNS;
                }

                public List<String> uniqueKey() {
                    return List.of("fixtureKey");
                }

                public List<String> dependsOn() {
                    return List.of();
                }

                public List<String> requiredPermissions() {
                    return List.of("demo:request:create");
                }

                public RowResult validate(ImportRow row, ImportContext context) {
                    return new RowResult(
                            row.values().get("fixtureKey").toString().startsWith("bad-")
                                    ? List.of(new ImportFieldError("fixtureKey", "受控校验失败"))
                                    : List.of());
                }

                public UpsertResult upsert(ImportRow row, ImportContext context) {
                    String key = row.values().get("fixtureKey").toString();
                    var result =
                            jdbc.queryForObject(
                                    "insert into sys.controlled_import_fixture(fixture_key) values (?) on conflict(fixture_key) do update set fixture_key=excluded.fixture_key returning id, (xmax=0) as created",
                                    (rs, n) ->
                                            new UpsertResult(
                                                    rs.getObject("id", UUID.class),
                                                    rs.getBoolean("created"),
                                                    Map.of()),
                                    key);
                    if (key.equals("fail-550")) throw new IllegalStateException("受控批次失败");
                    return result;
                }
            };
        }
    }
}

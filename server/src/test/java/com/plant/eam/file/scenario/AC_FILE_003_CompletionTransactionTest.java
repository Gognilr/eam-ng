package com.plant.eam.file.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.file.api.FileUploadInitRequest;
import com.plant.eam.file.app.FileUploadService;
import com.plant.eam.org.support.OrgApiScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@DemoIntegrationTest
@org.springframework.test.context.TestPropertySource(
        properties = "eam.file.storage-root=./isolatedchunks")
class AC_FILE_003_CompletionTransactionTest extends OrgApiScenarioSupport {
    @Autowired FileUploadService uploads;

    @Test
    @DisplayName("AC-FILE-003 完成回滚不漏对象，原分片可并发重试")
    void commit() throws Exception {
        var op = createOrgOperator();
        authenticateAs(op);
        try {
            var data = sampleJpeg();
            var id = UUID.randomUUID();
            uploads.initialize(
                    new FileUploadInitRequest(
                            id,
                            "PHOTO",
                            "sample.jpg",
                            data.length,
                            HexFormat.of()
                                    .formatHex(
                                            java.security.MessageDigest.getInstance("SHA-256")
                                                    .digest(data)),
                            null));
            uploads.putChunk(id, 0, data);
            uploads.putChunk(id, 0, data);
            var root =
                    java.nio.file.Path.of(
                            jdbcTemplate.queryForObject(
                                    "select root_path from sys.file_volume where code=(select volume_code from sys.file_upload where file_id=?)",
                                    String.class,
                                    id));
            var baseline = storedFiles(root);
            jdbcTemplate.execute(
                    "alter table sys.file_upload add constraint probe_failure check (status <> 'COMPLETE')");
            try {
                assertThatThrownBy(() -> uploads.complete(id))
                        .hasStackTraceContaining("probe_failure");
            } finally {
                jdbcTemplate.execute("alter table sys.file_upload drop constraint probe_failure");
            }
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select status from sys.file_upload where file_id=?",
                                    String.class,
                                    id))
                    .isEqualTo("UPLOADING");
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.file_object where id=?",
                                    Integer.class,
                                    id))
                    .as("partial commit")
                    .isZero();
            assertThat(storedFiles(root)).isEqualTo(baseline);
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            try (var threads = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                java.util.concurrent.Callable<UUID> complete =
                        () -> {
                            authenticateAs(op);
                            try {
                                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                                return uploads.complete(id).id();
                            } finally {
                                org.springframework.security.core.context.SecurityContextHolder
                                        .clearContext();
                            }
                        };
                var first = threads.submit(complete);
                var second = threads.submit(complete);
                assertThat(first.get(30, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(id);
                assertThat(second.get(30, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(id);
            }
            assertThat(uploads.complete(id).id()).isEqualTo(id);
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.file_object where id=?",
                                    Integer.class,
                                    id))
                    .isOne();
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select status from sys.file_upload where file_id=?",
                                    String.class,
                                    id))
                    .isEqualTo("COMPLETE");
            assertThat(root.resolve(".uploads").resolve(id.toString())).doesNotExist();
            var bad = UUID.randomUUID();
            uploads.initialize(
                    new FileUploadInitRequest(
                            bad, "PHOTO", "bad.jpg", data.length, "0".repeat(64), null));
            uploads.putChunk(bad, 0, data);
            assertThatThrownBy(() -> uploads.complete(bad))
                    .isInstanceOf(com.plant.eam.common.api.BizException.class);
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select status from sys.file_upload where file_id=?",
                                    String.class,
                                    bad))
                    .isEqualTo("FAILED");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    private Set<java.nio.file.Path> storedFiles(java.nio.file.Path root) throws Exception {
        try (var paths = java.nio.file.Files.walk(root)) {
            return paths.filter(java.nio.file.Files::isRegularFile)
                    .collect(java.util.stream.Collectors.toSet());
        }
    }
}

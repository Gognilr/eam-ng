package com.plant.eam.file.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.file.app.FileMaintenanceService;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
class AC_FILE_003_UploadExpiryTest extends PostgresTestSupport {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private FileMaintenanceService maintenance;

    @Test
    @Transactional
    @DisplayName("AC-FILE-003 已清理的历史会话不阻塞新到期会话，遗留分片分批重试")
    void retainedHistoryDoesNotStarveNewSessionsOrRetries(@TempDir Path root) throws Exception {
        String volume = "EXPIRY_FIXTURE";
        jdbc.update(
                "insert into sys.file_volume(code,name,root_path,kind) values(?,?,?,'ONLINE')",
                volume,
                "测试卷",
                root.toString());
        for (int i = 1; i <= 101; i++) {
            insertSession(volume, new UUID(0, i), "EXPIRED", -3);
        }
        UUID retry = new UUID(0, 101);
        UUID due = UUID.randomUUID();
        UUID live = UUID.randomUUID();
        insertSession(volume, due, "UPLOADING", -1);
        insertSession(volume, live, "UPLOADING", 1);
        for (UUID id : new UUID[] {retry, due, live}) {
            Files.writeString(
                    Files.createDirectories(root.resolve(".uploads/" + id)).resolve("0.part"),
                    "测试分片");
        }

        maintenance.expireUploads();
        assertThat(status(due)).isEqualTo("EXPIRED");
        assertThat(root.resolve(".uploads/" + due)).doesNotExist();
        assertThat(root.resolve(".uploads/" + retry + "/0.part")).exists();
        maintenance.expireUploads();
        assertThat(root.resolve(".uploads/" + retry)).doesNotExist();
        assertThat(status(retry)).isEqualTo("EXPIRED");
        assertThat(status(live)).isEqualTo("UPLOADING");
        assertThat(root.resolve(".uploads/" + live + "/0.part")).exists();
    }

    private void insertSession(String volume, UUID fileId, String status, int days) {
        jdbc.update(
                "insert into"
                        + " sys.file_upload(file_id,category,original_name,total_size,chunk_size,expected_sha256,volume_code,temp_path,status,expires_at)"
                        + " values(?,'DOCUMENT','test.txt',1,1,repeat('0',64),?,?,?,current_timestamp +"
                        + " ? * interval '1 day')",
                fileId,
                volume,
                ".uploads/" + fileId,
                status,
                days);
    }

    private String status(UUID id) {
        return jdbc.queryForObject(
                "select status from sys.file_upload where file_id = ?", String.class, id);
    }
}

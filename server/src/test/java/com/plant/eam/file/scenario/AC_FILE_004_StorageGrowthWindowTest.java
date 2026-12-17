package com.plant.eam.file.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.file.FileScenarioSupport;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@DemoIntegrationTest
class AC_FILE_004_StorageGrowthWindowTest extends FileScenarioSupport {

    @Test
    @Transactional
    @DisplayName("AC-FILE-004 存储统计在 UTC 数据库连接中仍按上海完整自然月归集")
    void storageStatsKeepBusinessMonthBoundariesAcrossDatabaseTimeZones() throws Exception {
        var users = createDemoUsers();
        grantStoragePermissions(users);
        var session = login(users.authorUsername(), users.authorPassword());
        jdbcTemplate.execute("set local time zone 'UTC'");
        String code = "MONTH_WINDOW_FIXTURE";
        jdbcTemplate.update(
                "insert into sys.file_volume(code,name,root_path,kind,status) values(?,?,?,'ARCHIVE','OFFLINE')",
                code,
                "测试归档卷",
                "/unused/offline-volume");
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        var end = YearMonth.now(clock.withZone(zone));
        var start = end.minusMonths(12);
        OffsetDateTime lower = start.atDay(1).atStartOfDay(zone).toOffsetDateTime();
        OffsetDateTime upper = end.atDay(1).atStartOfDay(zone).toOffsetDateTime();
        blob(code, lower.minusSeconds(1), 13);
        blob(code, lower, 17);
        blob(code, lower.plusMonths(1).plusHours(1), 19);
        blob(code, upper.minusSeconds(1), 23);
        blob(code, upper, 29);

        var result =
                mockMvc.perform(get("/api/v1/file/stats").session(session))
                        .andExpect(status().isOk())
                        .andReturn();
        Map<String, Long> growth = new HashMap<>();
        for (var volume :
                objectMapper
                        .readTree(result.getResponse().getContentAsByteArray())
                        .get("volumes")) {
            if (code.equals(volume.get("code").asString())) {
                for (var entry : volume.get("monthlyGrowth")) {
                    growth.put(entry.get("month").asString(), entry.get("addedBytes").asLong());
                }
            }
        }
        assertThat(growth)
                .hasSize(12)
                .containsEntry(start.toString(), 17L)
                .containsEntry(start.plusMonths(1).toString(), 19L)
                .containsEntry(end.minusMonths(1).toString(), 23L);
        assertThat(growth.values().stream().mapToLong(Long::longValue).sum()).isEqualTo(59);
    }

    private void blob(String code, OffsetDateTime created, long size) {
        String digest = UUID.randomUUID().toString().replace("-", "").repeat(2);
        jdbcTemplate.update(
                "insert into sys.file_blob(created_at,sha256,size_bytes,mime_type,volume_code,rel_path) values(?,?,?,'application/octet-stream',?,?)",
                created,
                digest,
                size,
                code,
                digest);
    }
}

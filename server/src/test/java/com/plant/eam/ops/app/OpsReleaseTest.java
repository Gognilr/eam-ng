package com.plant.eam.ops.app;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.support.*;
import java.time.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;

@DemoIntegrationTest
class OpsReleaseTest extends DemoScenarioSupport {
    @Autowired ReleaseService releases;

    @Test
    @DisplayName("启动版本相同不追加，版本变化保留上次版本；缺失元数据不伪造版本")
    void releaseRecordsAreAppendOnlyAcrossVersionChanges() {
        Integer initial =
                jdbcTemplate.queryForObject("select count(*) from sys.ops_release", Integer.class);
        releases.record(null, null, null);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.ops_release", Integer.class))
                .isEqualTo(initial);
        releases.record("controlled-1", Instant.parse("2026-09-30T10:00:00Z"), null);
        releases.record("controlled-1", Instant.parse("2026-09-30T11:00:00Z"), null);
        releases.record("controlled-2", Instant.parse("2026-09-30T12:00:00Z"), null);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.ops_release", Integer.class))
                .isEqualTo(initial + 2);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select previous_version from sys.ops_release where release_version='controlled-2'",
                                String.class))
                .isEqualTo("controlled-1");
    }
}

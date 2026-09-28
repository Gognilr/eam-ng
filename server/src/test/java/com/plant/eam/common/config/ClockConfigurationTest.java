package com.plant.eam.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ClockConfigurationTest {

    @Test
    @DisplayName("系统 Clock 使用 Asia/Shanghai 时区")
    void systemClockUsesConfiguredZone() {
        assertThat(new ClockConfiguration().systemClock().getZone())
                .isEqualTo(ZoneId.of("Asia/Shanghai"));
    }
}

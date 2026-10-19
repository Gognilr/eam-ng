package com.plant.eam.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class IdsTest {

    @Test
    @DisplayName("Ids.newId 生成 UUIDv7 并使用注入 Clock 的时间戳")
    void createsVersionSevenUuidFromInjectedClock() {
        Instant instant = Instant.parse("2026-09-28T00:00:00Z");
        Ids ids = new Ids(Clock.fixed(instant, ZoneId.of("Asia/Shanghai")));

        UUID id = ids.newId();

        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
        assertThat((id.getMostSignificantBits() >>> 16) & 0x0000ffffffffffffL)
                .isEqualTo(instant.toEpochMilli());
    }
}

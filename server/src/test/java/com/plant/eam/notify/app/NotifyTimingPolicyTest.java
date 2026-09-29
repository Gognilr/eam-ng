package com.plant.eam.notify.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.NotifyCategory;
import com.plant.eam.config.api.ParamApi;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class NotifyTimingPolicyTest {
    private final ParamApi parameters = mock(ParamApi.class);
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void digestUsesChangedTimeAndZoneFromParameters() {
        when(parameters.requiredValue("notify.digest"))
                .thenReturn(
                        "{\"quietStart\":\"22:00\",\"quietEnd\":\"07:00\",\"dailyDigestTime\":\"09:30\",\"timeZone\":\"UTC\"}");
        var policy =
                new NotifyTimingPolicy(
                        parameters,
                        mapper,
                        Clock.fixed(Instant.parse("2026-09-29T15:00:00Z"), ZoneOffset.UTC));
        assertThat(policy.scheduledAt(NotifyCategory.DUE, "DAILY_DIGEST", true))
                .isEqualTo(OffsetDateTime.parse("2026-09-30T09:30:00Z"));
    }

    @Test
    void daytimeQuietPeriodEndsOnTheSameDay() {
        when(parameters.requiredValue("notify.digest"))
                .thenReturn(
                        "{\"quietStart\":\"09:00\",\"quietEnd\":\"18:00\",\"dailyDigestTime\":\"08:00\",\"timeZone\":\"UTC\"}");
        var policy =
                new NotifyTimingPolicy(
                        parameters,
                        mapper,
                        Clock.fixed(Instant.parse("2026-09-29T10:00:00Z"), ZoneOffset.UTC));
        assertThat(policy.scheduledAt(NotifyCategory.TODO, "ONCE", true))
                .isEqualTo(OffsetDateTime.parse("2026-09-29T18:00:00Z"));
    }

    @Test
    void digestTimeInsideQuietPeriodIsRejected() {
        when(parameters.requiredValue("notify.digest"))
                .thenReturn(
                        "{\"quietStart\":\"22:00\",\"quietEnd\":\"07:00\",\"dailyDigestTime\":\"06:00\",\"timeZone\":\"UTC\"}");
        var policy =
                new NotifyTimingPolicy(
                        parameters,
                        mapper,
                        Clock.fixed(Instant.parse("2026-09-29T10:00:00Z"), ZoneOffset.UTC));
        assertThatThrownBy(() -> policy.scheduledAt(NotifyCategory.DUE, "DAILY_DIGEST", true))
                .isInstanceOf(BizException.class);
    }
}

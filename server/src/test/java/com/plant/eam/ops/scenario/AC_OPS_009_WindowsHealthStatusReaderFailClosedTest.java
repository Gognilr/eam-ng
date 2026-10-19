package com.plant.eam.ops.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.config.api.ParamApi;
import com.plant.eam.ops.api.HealthMonitorView;
import com.plant.eam.ops.infra.WindowsHealthStatusReader;
import java.time.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

class AC_OPS_009_WindowsHealthStatusReaderFailClosedTest {
    @ParameterizedTest
    @MethodSource("invalidConfiguration")
    @DisplayName("AC-OPS-009 实际读者缺身份/目录或非法配置失败关闭；不提供真实Windows身份")
    void invalidConfigurationNeverReturnsTrustedState(
            String monitor, String reader, String directory, int age) {
        var parameters = mock(ParamApi.class);
        when(parameters.requiredValue("ops.health.monitor-account")).thenReturn(monitor);
        when(parameters.requiredValue("ops.health.reader-account")).thenReturn(reader);
        when(parameters.requiredValue("ops.health.status-dir")).thenReturn(directory);
        when(parameters.requiredInteger("ops.health.max-age-min")).thenReturn(age);
        assertUnavailable(
                new WindowsHealthStatusReader(
                                parameters,
                                JsonMapper.builder().build(),
                                Clock.fixed(Instant.parse("2026-10-07T12:00:00Z"), ZoneOffset.UTC))
                        .read());
    }

    @Test
    @DisplayName("AC-OPS-009 配置提供方异常不泄漏原文且拒绝可信状态")
    void configurationFailureReturnsOnlyUnavailableSummary() {
        var parameters = mock(ParamApi.class);
        when(parameters.requiredValue(anyString()))
                .thenThrow(new IllegalStateException("SYNTHETIC_INTERNAL_PATH_AND_IDENTITY"));
        var result =
                new WindowsHealthStatusReader(
                                parameters,
                                JsonMapper.builder().build(),
                                Clock.fixed(Instant.parse("2026-10-07T12:00:00Z"), ZoneOffset.UTC))
                        .read();
        assertUnavailable(result);
        assertThat(result.toString()).doesNotContain("SYNTHETIC_INTERNAL_PATH_AND_IDENTITY");
    }

    private static Stream<Arguments> invalidConfiguration() {
        String directory = "C:/controlled-health-status-not-accessed";
        return Stream.of(
                Arguments.of(null, "controlled-reader", directory, 31),
                Arguments.of("", "controlled-reader", directory, 31),
                Arguments.of("controlled-monitor", null, directory, 31),
                Arguments.of("controlled-monitor", " ", directory, 31),
                Arguments.of("controlled-monitor", "controlled-reader", null, 31),
                Arguments.of("controlled-monitor", "controlled-reader", "", 31),
                Arguments.of("x".repeat(201), "controlled-reader", directory, 31),
                Arguments.of("controlled-monitor", "x".repeat(201), directory, 31),
                Arguments.of("controlled-monitor", "controlled-reader", "x".repeat(1025), 31),
                Arguments.of("controlled-monitor", "controlled-reader", directory, 4),
                Arguments.of("controlled-monitor", "controlled-reader", directory, 1441));
    }

    private static void assertUnavailable(HealthMonitorView result) {
        assertThat(result)
                .isEqualTo(
                        new HealthMonitorView(
                                "UNAVAILABLE", null, 0, false, false, false, true, false));
    }
}

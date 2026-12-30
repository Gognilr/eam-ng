package com.plant.eam.inspection.scenario;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.domain.ExecutionRules.*;
import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;
import org.junit.jupiter.api.*;

@DisplayName("AC-INSP-002 原点刷卡、观察项批填与测点原值")
class AC_INSP_002_ExecutionTest {
    private final UUID item = UUID.randomUUID();
    private final OffsetDateTime end = OffsetDateTime.parse("2026-12-27T10:00:00+08:00");
    private final CheckOptions options =
            new CheckOptions(
                    List.of(),
                    List.of(),
                    List.of(new InspectionOption("NOISE", "模拟异响", Severity.WARN)));

    private CheckDefinition definition(CheckType type) {
        return new CheckDefinition(
                "A",
                "模拟检查",
                Layer.PATROL,
                type,
                List.of(),
                type == CheckType.MEASURE ? "U" : null,
                null,
                type == CheckType.MEASURE ? BigDecimal.TEN : null,
                null,
                type == CheckType.MEASURE ? new BigDecimal("15") : null,
                type == CheckType.COUNT ? Severity.URGENT : null,
                List.of(),
                List.of(UseState.RUNNING),
                null,
                null,
                null,
                PhotoRule.ON_ABNORMAL,
                null,
                null,
                null,
                1,
                true);
    }

    private Reading reading(
            String result, String phenomenon, BigDecimal num, Integer count, boolean photo) {
        return new Reading(
                UUID.randomUUID(),
                item,
                null,
                result,
                phenomenon,
                num,
                count,
                null,
                photo ? List.of(new Photo(UUID.randomUUID(), "a".repeat(64))) : List.of());
    }

    @Test
    void actualScanOrPhotoAndReason() {
        assertThatThrownBy(() -> requireTag("AA01", "BB01", null, List.of()))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> requireTag("AA01", null, "损坏", List.of()))
                .isInstanceOf(BizException.class);
        requireTag("AA01", null, "损坏", reading(null, null, null, null, true).photos());
        requireTag("AA01", "AA01", null, List.of());
    }

    @Test
    @DisplayName("AC-INSP-003 批量正常仅能填写适用的观察项，现象取原字典")
    void normalOnlyForObservation() {
        assertThat(
                        level(
                                definition(CheckType.OBSERVE),
                                reading("NORMAL", null, null, null, false),
                                options,
                                true))
                .isEqualTo(ResultLevel.NORMAL);
        assertThat(
                        level(
                                definition(CheckType.OBSERVE),
                                reading("ABNORMAL", "NOISE", null, null, true),
                                options,
                                false))
                .isEqualTo(ResultLevel.WARN);
        for (var type :
                List.of(CheckType.MEASURE, CheckType.COUNT, CheckType.PHOTO, CheckType.TEXT))
            assertThatThrownBy(
                            () ->
                                    level(
                                            definition(type),
                                            reading("NORMAL", null, null, null, false),
                                            options,
                                            true))
                    .isInstanceOf(BizException.class);
        assertThatThrownBy(
                        () ->
                                level(
                                        definition(CheckType.OBSERVE),
                                        reading("ABNORMAL", "OTHER", null, null, true),
                                        options,
                                        false))
                .isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("AC-INSP-004 超限和正计数按原级别留证，缺图不接受")
    void values() {
        var m = definition(CheckType.MEASURE);
        assertThat(level(m, reading(null, null, BigDecimal.TEN, null, false), options, false))
                .isEqualTo(ResultLevel.NORMAL);
        assertThat(
                        level(
                                m,
                                reading(null, null, new BigDecimal("15.000001"), null, true),
                                options,
                                false))
                .isEqualTo(ResultLevel.ALARM);
        assertThatThrownBy(
                        () ->
                                level(
                                        m,
                                        reading(null, null, new BigDecimal("11"), null, false),
                                        options,
                                        false))
                .isInstanceOf(BizException.class);
        assertThat(
                        level(
                                definition(CheckType.COUNT),
                                reading(null, null, null, 1, true),
                                options,
                                false))
                .isEqualTo(ResultLevel.URGENT);
        assertThatThrownBy(
                        () ->
                                level(
                                        definition(CheckType.COUNT),
                                        reading(null, null, null, -1, true),
                                        options,
                                        false))
                .isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("AC-INSP-007 分开记录按时迟传、超时完成和超过补交窗口")
    void preservesWindow() {
        assertThat(timing(end, end.minusSeconds(1), end.plusMinutes(1), 2, false))
                .isEqualTo(Timing.DELAYED_UPLOAD);
        assertThat(timing(end, end.plusMinutes(10), end.plusMinutes(10), 2, false))
                .isEqualTo(Timing.LATE);
        assertThat(timing(end, end.plusMinutes(30), end.minusMinutes(1), 2, true))
                .isEqualTo(Timing.SUSPECT);
        assertThatThrownBy(() -> timing(end, end, end.plusHours(2).plusSeconds(1), 2, false))
                .isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("AC-INSP-008 开关关闭、无责任对象不补造扣分")
    void penaltyRecipients() {
        var team = UUID.randomUUID();
        assertThat(targets(false, "BOTH", team, item)).isEmpty();
        assertThat(targets(true, "BOTH", team, null)).containsOnlyKeys("TEAM");
        assertThat(targets(true, "PERSON", team, item)).containsEntry("PERSON", item);
    }

    @Test
    @DisplayName("AC-INSP-009 以设备原时刻比较步行间隔，按指定测点连续等值提示")
    void checksRawEvidence() {
        assertThat(tooFast(end, end.plusSeconds(10), 20, null)).isTrue();
        assertThat(tooFast(end, end.plusSeconds(10), 10, 20)).isFalse();
        assertThat(tooFast(end, end.plusSeconds(10), null, null)).isFalse();
        assertThat(repeated(BigDecimal.ONE, List.of(BigDecimal.ONE, new BigDecimal("1.00")), 3))
                .isTrue();
        assertThat(repeated(BigDecimal.ONE, List.of(BigDecimal.TEN, BigDecimal.ONE), 3)).isFalse();
        assertThat(repeated(BigDecimal.ONE, List.of(BigDecimal.ONE), 3)).isFalse();
    }
}

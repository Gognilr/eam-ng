package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.domain.SpecialRegistrationDates;
import com.plant.eam.common.api.BizException;
import java.time.LocalDate;
import org.junit.jupiter.api.*;

@DisplayName("AC-ASSET-013 Q-562日期纯规则；非登记PUT/监管联调")
class AC_ASSET_013_SpecialRegistrationDatesTest {
    @Test
    @DisplayName("AC-ASSET-013 日历加月覆盖平年/闰年月末及跨年，不按固定天数换算")
    void calculatesCalendarMonths() {
        assertThat(SpecialRegistrationDates.resolve(LocalDate.of(2024, 1, 31), 1, false, null))
                .isEqualTo(LocalDate.of(2024, 2, 29));
        assertThat(SpecialRegistrationDates.resolve(LocalDate.of(2023, 1, 31), 1, false, null))
                .isEqualTo(LocalDate.of(2023, 2, 28));
        assertThat(SpecialRegistrationDates.resolve(LocalDate.of(2024, 2, 29), 12, false, null))
                .isEqualTo(LocalDate.of(2025, 2, 28));
        assertThat(SpecialRegistrationDates.resolve(LocalDate.of(2024, 12, 15), 2, false, null))
                .isEqualTo(LocalDate.of(2025, 2, 15));
    }

    @Test
    @DisplayName("AC-ASSET-013 自动模式资料不全时为空，不造默认周期或日期")
    void keepsIncompleteDateUnknown() {
        assertThat(SpecialRegistrationDates.resolve(null, 12, false, null)).isNull();
        assertThat(SpecialRegistrationDates.resolve(LocalDate.of(2024, 1, 31), null, false, null))
                .isNull();
        assertThat(SpecialRegistrationDates.resolve(null, null, false, null)).isNull();
    }

    @Test
    @DisplayName("AC-ASSET-013 手工日期原值保存，切回自动重新计算")
    void preservesManualThenRecalculates() {
        LocalDate last = LocalDate.of(2024, 1, 31), manual = LocalDate.of(2025, 3, 7);
        assertThat(SpecialRegistrationDates.resolve(last, 12, true, manual)).isEqualTo(manual);
        assertThat(SpecialRegistrationDates.resolve(null, null, true, manual)).isEqualTo(manual);
        assertThat(SpecialRegistrationDates.resolve(last, 12, false, null))
                .isEqualTo(LocalDate.of(2025, 1, 31));
        assertThat(SpecialRegistrationDates.resolve(last, 12, false, LocalDate.of(2025, 1, 31)))
                .isEqualTo(LocalDate.of(2025, 1, 31));
    }

    @Test
    @DisplayName("AC-ASSET-013 两模式拒绝非正周期，手工缺日期或自动覆盖均拒绝")
    void rejectsInvalidInputs() {
        LocalDate last = LocalDate.of(2024, 1, 31), next = LocalDate.of(2025, 3, 7);
        for (int cycle : new int[] {0, -1, Integer.MIN_VALUE}) {
            rejects(() -> SpecialRegistrationDates.resolve(last, cycle, false, null));
            rejects(() -> SpecialRegistrationDates.resolve(last, cycle, true, next));
        }
        rejects(() -> SpecialRegistrationDates.resolve(last, 12, true, null));
        rejects(() -> SpecialRegistrationDates.resolve(last, 12, false, next));
        rejects(() -> SpecialRegistrationDates.resolve(null, 12, false, next));
    }

    @Test
    @DisplayName("AC-ASSET-013 超出可表示日期范围时业务拒绝，不让运行时异常泄漏")
    void rejectsDateOverflow() {
        rejects(() -> SpecialRegistrationDates.resolve(LocalDate.MAX, 1, false, null));
    }

    void rejects(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> {
                            assertThat(e.code()).isEqualTo("ASSET-026");
                            assertThat(e.status().value()).isEqualTo(422);
                        });
    }
}

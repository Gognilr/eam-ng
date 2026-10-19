package com.plant.eam.asset.domain;

import com.plant.eam.common.api.BizException;
import java.time.DateTimeException;
import java.time.LocalDate;

/** 规格：主数据第9节/B01 Q-562已确认的日历月和手工日期合同。 */
public final class SpecialRegistrationDates {
    private SpecialRegistrationDates() {}

    public static LocalDate resolve(
            LocalDate last, Integer cycleMonths, boolean manual, LocalDate submittedNext) {
        // 规格：Q-562周期可空、非空正整数；手工模式也不得保存非法周期。
        if (cycleMonths != null && cycleMonths <= 0) throw invalid();
        if (manual) {
            if (submittedNext == null) throw invalid();
            return submittedNext;
        }
        final LocalDate calculated;
        try {
            calculated = last == null || cycleMonths == null ? null : last.plusMonths(cycleMonths);
        } catch (DateTimeException ex) {
            throw invalid();
        }
        if (submittedNext != null && !submittedNext.equals(calculated)) throw invalid();
        return calculated;
    }

    private static BizException invalid() {
        return new BizException(AssetErrors.SPECIAL_REGISTRATION_DATE_INVALID);
    }
}

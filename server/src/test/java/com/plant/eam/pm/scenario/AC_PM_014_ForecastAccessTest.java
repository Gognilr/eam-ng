package com.plant.eam.pm.scenario;

import static com.plant.eam.pm.scenario.AC_PM_014_ForecastTest.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.FeatureFlagApi;
import com.plant.eam.inspection.api.ConditionSeries;
import com.plant.eam.pm.app.*;
import java.util.*;
import org.junit.jupiter.api.*;

@DisplayName("AC-PM-014 预测可见范围与失权")
class AC_PM_014_ForecastAccessTest {
    @Test
    void offDoesNotFetchOrWrite() {
        var flags = mock(FeatureFlagApi.class);
        var source = mock(ConditionSeries.class);
        var ledger = mock(ForecastLedger.class);
        var job =
                new ForecastJob(
                        flags, source, ledger, mock(ForecastValidation.class), mock(PmStore.class));
        job.run();
        verifyNoInteractions(source, ledger);
    }

    @Test
    void staleOutsideScopeAndRevocation() {
        var store = mock(PmStore.class);
        var source = mock(ConditionSeries.class);
        var actor = UUID.randomUUID();
        var trace = line(12, i -> 80 + 5 * i);
        var id = UUID.randomUUID();
        when(store.require("forecast:view"))
                .thenReturn(actor)
                .thenThrow(new BizException(com.plant.eam.common.CommonErrors.ACCESS_DENIED));
        var access = new ForecastAccess(store, source, mock(ForecastPeople.class));
        assertThat(access.visible(id, trace, false)).isFalse();
        assertThatThrownBy(() -> access.visible(id, trace, false)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ForecastAccess.checkAction("dismiss", true, 1, 0, "原因"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ForecastAccess.checkAction("dismiss", false, 1, 1, "原因"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ForecastAccess.checkAction("dismiss", true, 1, 1, "  "))
                .isInstanceOf(BizException.class);
    }
}

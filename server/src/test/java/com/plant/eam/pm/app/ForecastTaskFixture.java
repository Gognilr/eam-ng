package com.plant.eam.pm.app;

import static org.mockito.Mockito.*;

import com.plant.eam.maint.api.MaintenanceOrderApi;
import java.math.BigDecimal;
import java.util.List;

/** 在同包测试中配置包内工单转换，避免扩大生产接口。 */
public final class ForecastTaskFixture {
    private ForecastTaskFixture() {}

    public static void configure(OrderGeneration generation) {
        when(generation.task(any(), any(), isNull()))
                .thenAnswer(
                        call ->
                                new MaintenanceOrderApi.Task(
                                        call.getArgument(0),
                                        null,
                                        "轴承复查",
                                        BigDecimal.ONE,
                                        BigDecimal.ZERO,
                                        List.of(),
                                        List.of(),
                                        List.of()));
    }
}

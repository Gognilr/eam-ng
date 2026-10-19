package com.plant.eam.sync.app;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleSyncDatasetDef;
import com.plant.eam.common.module.SyncDatasetKind;
import com.plant.eam.common.module.SyncDatasetProvider;
import com.plant.eam.common.module.SyncOperationHandler;
import com.plant.eam.sync.domain.SyncErrors;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("同步目录必须绑定唯一真实模块提供方")
class SyncProviderRegistryTest {

    @Test
    @DisplayName("模块声明数据集但没有提供方时拒绝，不将其当作空数据集")
    void declaredDatasetWithoutProviderFailsClosed() {
        EamModule inspection = inspectionModule();
        ModuleStatusApi modules = enabledModules();
        SyncProviderRegistry registry =
                new SyncProviderRegistry(List.of(inspection), List.of(), List.of(), modules);

        assertThatThrownBy(() -> registry.dataset("insp.task", "EX_PAD"))
                .isInstanceOf(BizException.class)
                .extracting(exception -> ((BizException) exception).code())
                .isEqualTo(SyncErrors.DATASET_PROVIDER_UNAVAILABLE.code());
    }

    @Test
    @DisplayName("同一数据集有多个提供方时拒绝，不能任选其一")
    void duplicateDatasetProvidersFailClosed() {
        EamModule inspection = inspectionModule();
        SyncDatasetProvider first = datasetProvider();
        SyncDatasetProvider second = datasetProvider();
        SyncProviderRegistry registry =
                new SyncProviderRegistry(
                        List.of(inspection), List.of(first, second), List.of(), enabledModules());

        assertThatThrownBy(() -> registry.dataset("insp.task", "EX_PAD"))
                .isInstanceOf(BizException.class)
                .extracting(exception -> ((BizException) exception).code())
                .isEqualTo(SyncErrors.DATASET_PROVIDER_UNAVAILABLE.code());
    }

    @Test
    @DisplayName("上传操作没有唯一真实处理方时拒绝，不调用业务表或空实现")
    void operationWithoutHandlerFailsClosed() {
        EamModule inspection = inspectionModule();
        SyncProviderRegistry registry =
                new SyncProviderRegistry(
                        List.of(inspection), List.of(), List.of(), enabledModules());

        assertThatThrownBy(() -> registry.operation("insp.record.submit", "EX_PAD"))
                .isInstanceOf(BizException.class)
                .extracting(exception -> ((BizException) exception).code())
                .isEqualTo(SyncErrors.OPERATION_HANDLER_UNAVAILABLE.code());
    }

    @Test
    @DisplayName("SPI 契约：操作处理器未允许 PHONE 终端时拒绝注册")
    void operationRejectsDeviceKindOutsideProviderAllowlist() {
        EamModule inspection = inspectionModule();
        SyncOperationHandler provider = mock(SyncOperationHandler.class);
        when(provider.moduleCode()).thenReturn("insp");
        when(provider.operationCode()).thenReturn("insp.record.submit");
        when(provider.allowedDeviceKinds()).thenReturn(Set.of("EX_PAD", "EX_PHONE"));
        SyncProviderRegistry registry =
                new SyncProviderRegistry(
                        List.of(inspection), List.of(), List.of(provider), enabledModules());

        assertThatThrownBy(() -> registry.operation("insp.record.submit", "PHONE"))
                .isInstanceOf(BizException.class)
                .extracting(exception -> ((BizException) exception).code())
                .isEqualTo(SyncErrors.OPERATION_HANDLER_UNAVAILABLE.code());
    }

    private static EamModule inspectionModule() {
        EamModule module = mock(EamModule.class);
        when(module.code()).thenReturn("insp");
        when(module.syncDatasets())
                .thenReturn(
                        List.of(
                                new ModuleSyncDatasetDef(
                                        "insp.task",
                                        SyncDatasetKind.WINDOWED,
                                        "当前用户和终端可见任务",
                                        Set.of("name", "state"),
                                        Set.of("EX_PAD"))));
        return module;
    }

    private static SyncDatasetProvider datasetProvider() {
        SyncDatasetProvider provider = mock(SyncDatasetProvider.class);
        when(provider.moduleCode()).thenReturn("insp");
        when(provider.datasetCode()).thenReturn("insp.task");
        return provider;
    }

    private static ModuleStatusApi enabledModules() {
        ModuleStatusApi modules = mock(ModuleStatusApi.class);
        when(modules.isEnabled("insp")).thenReturn(true);
        return modules;
    }
}

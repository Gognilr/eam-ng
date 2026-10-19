package com.plant.eam.sync.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleSyncDatasetDef;
import com.plant.eam.common.module.SyncDatasetProvider;
import com.plant.eam.common.module.SyncOperationHandler;
import com.plant.eam.sync.domain.SyncErrors;
import java.util.List;
import org.springframework.stereotype.Component;

/** Resolves only capabilities declared and implemented by exactly one source module. */
@Component
final class SyncProviderRegistry {

    private final List<EamModule> modules;
    private final List<SyncDatasetProvider> datasets;
    private final List<SyncOperationHandler> operations;
    private final ModuleStatusApi moduleStatus;

    SyncProviderRegistry(
            List<EamModule> modules,
            List<SyncDatasetProvider> datasets,
            List<SyncOperationHandler> operations,
            ModuleStatusApi moduleStatus) {
        this.modules = List.copyOf(modules);
        this.datasets = List.copyOf(datasets);
        this.operations = List.copyOf(operations);
        this.moduleStatus = moduleStatus;
    }

    DatasetBinding dataset(String code, String deviceKind) {
        List<DatasetBinding> definitions =
                modules.stream()
                        .flatMap(
                                module ->
                                        module.syncDatasets().stream()
                                                .filter(
                                                        definition ->
                                                                definition.code().equals(code))
                                                .map(
                                                        definition ->
                                                                new DatasetBinding(
                                                                        module, definition, null)))
                        .toList();
        if (definitions.size() != 1) {
            throw new BizException(SyncErrors.DATASET_PROVIDER_UNAVAILABLE);
        }
        DatasetBinding definition = definitions.getFirst();
        if (!definition.definition().terminalKinds().contains(deviceKind)
                || !moduleStatus.isEnabled(definition.module().code())) {
            throw new BizException(SyncErrors.DATASET_PROVIDER_UNAVAILABLE);
        }
        List<SyncDatasetProvider> providers =
                datasets.stream()
                        .filter(provider -> provider.datasetCode().equals(code))
                        .filter(
                                provider ->
                                        provider.moduleCode().equals(definition.module().code()))
                        .toList();
        if (providers.size() != 1) {
            throw new BizException(SyncErrors.DATASET_PROVIDER_UNAVAILABLE);
        }
        return new DatasetBinding(
                definition.module(), definition.definition(), providers.getFirst());
    }

    OperationBinding operation(String code, String deviceKind) {
        List<SyncOperationHandler> providers =
                operations.stream()
                        .filter(provider -> provider.operationCode().equals(code))
                        .toList();
        if (providers.size() != 1) {
            throw new BizException(SyncErrors.OPERATION_HANDLER_UNAVAILABLE);
        }
        SyncOperationHandler provider = providers.getFirst();
        long moduleCount =
                modules.stream()
                        .filter(module -> module.code().equals(provider.moduleCode()))
                        .count();
        if (moduleCount != 1
                || !provider.allowedDeviceKinds().contains(deviceKind)
                || !moduleStatus.isEnabled(provider.moduleCode())) {
            throw new BizException(SyncErrors.OPERATION_HANDLER_UNAVAILABLE);
        }
        return new OperationBinding(provider.moduleCode(), provider);
    }

    record DatasetBinding(
            EamModule module, ModuleSyncDatasetDef definition, SyncDatasetProvider provider) {}

    record OperationBinding(String moduleCode, SyncOperationHandler handler) {}
}

package com.plant.eam.sync.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.MobileIdentityApi;
import com.plant.eam.iam.api.MobileIdentityApi.MobileTerminal;
import com.plant.eam.sync.app.SyncContracts.OperationCommand;
import com.plant.eam.sync.app.SyncContracts.OperationResult;
import com.plant.eam.sync.app.SyncContracts.PushCommand;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

@DisplayName("同步 push 请求批次上限")
class SyncPushBatchLimitTest {

    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-10-01T00:00:00Z");
    private static final UUID DEVICE_ID = UUID.fromString("0192c20a-7b7d-7000-8000-000000000010");

    @Test
    @DisplayName("51 项整批拒绝且不读取身份、不触碰任何操作处理协作者")
    void rejectsMoreThanFiftyOperationsBeforeTouchingCollaborators() {
        MobileIdentityApi identity = mock(MobileIdentityApi.class);
        ParamApi parameters = mock(ParamApi.class);
        SyncOperationProcessor processor = mock(SyncOperationProcessor.class);
        SyncOperationFailureRecorder failureRecorder = mock(SyncOperationFailureRecorder.class);
        SyncRequestHasher requestHasher = mock(SyncRequestHasher.class);
        SyncOperationLogRepository operationLogs = mock(SyncOperationLogRepository.class);
        SyncProviderRegistry providers = mock(SyncProviderRegistry.class);
        ModuleStatusApi moduleStatus = mock(ModuleStatusApi.class);
        SyncService service =
                service(
                        identity,
                        parameters,
                        processor,
                        failureRecorder,
                        requestHasher,
                        operationLogs,
                        providers,
                        moduleStatus);

        assertThatThrownBy(() -> service.push(new PushCommand(operations(51))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("每批最多上传 50 项操作");

        verifyNoInteractions(
                identity,
                parameters,
                processor,
                failureRecorder,
                operationLogs,
                providers,
                moduleStatus,
                requestHasher);
    }

    @Test
    @DisplayName("50 项按服务端顺序处理并返回 50 项结果")
    void acceptsFiftyOperations() {
        MobileIdentityApi identity = mock(MobileIdentityApi.class);
        ParamApi parameters = mock(ParamApi.class);
        SyncOperationProcessor processor = mock(SyncOperationProcessor.class);
        SyncOperationFailureRecorder failureRecorder = mock(SyncOperationFailureRecorder.class);
        SyncRequestHasher requestHasher = mock(SyncRequestHasher.class);
        SyncOperationLogRepository operationLogs = mock(SyncOperationLogRepository.class);
        SyncProviderRegistry providers = mock(SyncProviderRegistry.class);
        ModuleStatusApi moduleStatus = mock(ModuleStatusApi.class);
        MobileTerminal terminal =
                new MobileTerminal(
                        DEVICE_ID, "PAD-01", "EX_PAD", "SHARED", UUID.randomUUID(), null, "ACTIVE");
        when(identity.currentTerminal()).thenReturn(terminal);
        when(parameters.requiredInteger("sync.max-clock-skew-minutes")).thenReturn(10);
        when(requestHasher.sha256(any(OperationCommand.class))).thenReturn("a".repeat(64));
        when(processor.process(any(OperationCommand.class), eq(terminal), anyString(), eq(10)))
                .thenAnswer(
                        invocation -> {
                            OperationCommand operation = invocation.getArgument(0);
                            return new OperationResult(
                                    operation.opId().toString(), "APPLIED", null, null);
                        });
        SyncService service =
                service(
                        identity,
                        parameters,
                        processor,
                        failureRecorder,
                        requestHasher,
                        operationLogs,
                        providers,
                        moduleStatus);

        var result = service.push(new PushCommand(operations(50)));

        assertThat(result.results()).hasSize(50);
        assertThat(result.results()).allMatch(operation -> operation.status().equals("APPLIED"));
        verify(processor, times(50))
                .process(any(OperationCommand.class), eq(terminal), anyString(), eq(10));
        verify(operationLogs).touchPush(eq(DEVICE_ID), eq(NOW));
    }

    private SyncService service(
            MobileIdentityApi identity,
            ParamApi parameters,
            SyncOperationProcessor processor,
            SyncOperationFailureRecorder failureRecorder,
            SyncRequestHasher requestHasher,
            SyncOperationLogRepository operationLogs,
            SyncProviderRegistry providers,
            ModuleStatusApi moduleStatus) {
        return new SyncService(
                List.<EamModule>of(),
                moduleStatus,
                providers,
                identity,
                parameters,
                processor,
                failureRecorder,
                requestHasher,
                operationLogs,
                Clock.fixed(NOW.toInstant(), ZoneOffset.UTC),
                new ObjectMapper());
    }

    private static List<OperationCommand> operations(int count) {
        List<OperationCommand> operations = new ArrayList<>();
        for (int sequence = count; sequence > 0; sequence--) {
            operations.add(
                    new OperationCommand(
                            UUID.randomUUID(),
                            sequence,
                            "insp.record.submit",
                            UUID.randomUUID(),
                            new ObjectMapper().createObjectNode(),
                            List.of(),
                            NOW));
        }
        return operations;
    }
}

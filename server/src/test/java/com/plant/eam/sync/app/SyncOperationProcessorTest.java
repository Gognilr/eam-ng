package com.plant.eam.sync.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.plant.eam.iam.api.MobileIdentityApi;
import com.plant.eam.iam.api.MobileIdentityApi.MobileTerminal;
import com.plant.eam.iam.security.DevicePrincipal;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.sync.app.SyncContracts.OperationCommand;
import com.plant.eam.sync.app.SyncContracts.OperationResult;
import com.plant.eam.sync.domain.SyncErrors;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.ObjectMapper;

@DisplayName("离线操作必须有服务器可验证的用户证明")
class SyncOperationProcessorTest {

    private static final UUID DEVICE_ID = UUID.fromString("0192c20a-7b7d-7000-8000-000000000010");
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-09-30T12:00:00Z");

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("只有终端证书主体、没有在线用户或离线证明时记录最终 SYNC-001 拒绝")
    void terminalCertificateAloneDoesNotProveTheOperator() throws Exception {
        SyncOperationLogRepository logs = mock(SyncOperationLogRepository.class);
        when(logs.existing(eq(UUID.fromString("0192c20a-7b7d-7000-8000-000000000011"))))
                .thenReturn(Optional.empty());
        SyncProviderRegistry providers = mock(SyncProviderRegistry.class);
        MobileIdentityApi mobileIdentity = mock(MobileIdentityApi.class);
        SyncOperationProcessor processor =
                new SyncOperationProcessor(
                        logs,
                        providers,
                        mobileIdentity,
                        Clock.fixed(NOW.toInstant(), ZoneOffset.UTC));
        TerminalContext terminalContext =
                new TerminalContext(
                        DEVICE_ID,
                        "PAD-01",
                        "EX_PAD",
                        "SHARED",
                        UUID.fromString("0192c20a-7b7d-7000-8000-000000000012"),
                        null,
                        "ACTIVE",
                        "a".repeat(64));
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                                new DevicePrincipal(terminalContext), null, List.of()));
        MobileTerminal terminal =
                new MobileTerminal(
                        DEVICE_ID,
                        "PAD-01",
                        "EX_PAD",
                        "SHARED",
                        terminalContext.ownerOrgId(),
                        null,
                        "ACTIVE");
        OperationCommand operation =
                new OperationCommand(
                        UUID.fromString("0192c20a-7b7d-7000-8000-000000000011"),
                        1L,
                        "insp.record.submit",
                        UUID.fromString("0192c20a-7b7d-7000-8000-000000000013"),
                        new ObjectMapper().readTree("{}"),
                        List.of(),
                        NOW);

        OperationResult result = processor.process(operation, terminal, "a".repeat(64), 10);

        assertThat(result.status()).isEqualTo("REJECTED");
        assertThat(result.code()).isEqualTo(SyncErrors.OFFLINE_IDENTITY_UNPROVEN.code());
        verify(logs)
                .insertFinal(
                        eq(operation),
                        eq(DEVICE_ID),
                        isNull(),
                        eq("a".repeat(64)),
                        eq("UNPROVEN"),
                        eq(NOW),
                        eq(false),
                        eq("REJECTED"),
                        eq(SyncErrors.OFFLINE_IDENTITY_UNPROVEN.code()),
                        eq(SyncErrors.OFFLINE_IDENTITY_UNPROVEN.message()));
        verify(mobileIdentity, org.mockito.Mockito.never()).currentUserWithinTerminalScope();
        verify(providers, org.mockito.Mockito.never())
                .operation(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }
}

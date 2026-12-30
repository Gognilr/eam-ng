package com.plant.eam.submission.scenario;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.feature.api.FeatureGuardApi;
import com.plant.eam.iam.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.report.api.ReportingSourceApi;
import com.plant.eam.submission.app.LocalSubmission;
import com.plant.eam.submission.app.LocalSubmission.LocalMapping;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.*;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;

class AC_SBM_003_ReceiptTest {
    private final UUID user = UUID.randomUUID(),
            person = UUID.randomUUID(),
            unit = UUID.randomUUID();
    private final UUID record = UUID.randomUUID(),
            mapping = UUID.randomUUID(),
            source = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AuditApi audit = mock(AuditApi.class);
    private final FeatureGuardApi feature = mock(FeatureGuardApi.class);
    private final ReportingSourceApi evidence = mock(ReportingSourceApi.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
    private LocalSubmission service;

    @BeforeEach
    void setup() {
        var auth = mock(PermissionApi.class);
        var directory = mock(UserQueryApi.class);
        var directoryOrg = mock(OrgQueryApi.class);
        when(auth.has(eq(user), anyString())).thenReturn(true);
        when(directory.user(user))
                .thenReturn(Optional.of(new UserRef(user, person, unit, null, true)));
        when(directoryOrg.person(person)).thenReturn(new PersonRef(person, "虚构经办", unit, "ACTIVE"));
        when(directoryOrg.currentPostOrgUnitIds(person)).thenReturn(List.of(unit));
        when(feature.enabledForWrite("submission")).thenReturn(true);
        var rule =
                new LocalMapping(
                        mapping,
                        UUID.randomUUID(),
                        "HAZARD",
                        "MANUAL",
                        null,
                        1,
                        true,
                        List.of(),
                        null,
                        user,
                        List.of());
        when(db.queryForList(contains("select mapping_id"), eq(UUID.class), eq(record)))
                .thenReturn(List.of(mapping));
        when(db.query(
                        contains("submission.mapping where id=? for update"),
                        org.mockito.ArgumentMatchers.<RowMapper<LocalMapping>>any(),
                        eq(mapping)))
                .thenReturn(List.of(rule));
        when(db.queryForMap(contains("submission.record where id=? for update"), eq(record)))
                .thenReturn(Map.of("source_key", source, "status", "FAILED", "version", 2));
        service =
                new LocalSubmission(
                        db,
                        () -> new CurrentUser(user, "fiction", person, unit, false, List.of()),
                        auth,
                        directory,
                        directoryOrg,
                        evidence,
                        feature,
                        null,
                        null,
                        clock,
                        audit);
    }

    private void visible() {
        when(evidence.permitted(user, "HAZARD", source))
                .thenReturn(
                        List.of(
                                new ReportingSourceApi.SourceRow(
                                        source,
                                        4,
                                        OffsetDateTime.now(clock),
                                        Map.of("docNo", "虚构"),
                                        unit,
                                        false)));
    }

    @Test
    @DisplayName("AC-SBM-003 回执被另一处理人更新后旧版本不得重试")
    void moved() {
        visible();
        assertThrows(BizException.class, () -> service.change(record, "retry", 1));
        verify(db, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("AC-SBM-004 撤权后不允许借旧回执重发")
    void revoked() {
        assertThrows(BizException.class, () -> service.change(record, "retry", 2));
        verify(db, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("AC-SBM-005 停用时不读写需要重试的原件")
    void stopped() {
        when(feature.enabledForWrite("submission")).thenReturn(false);
        service.due();
        verifyNoInteractions(db, evidence, audit);
    }

    @Test
    @DisplayName("AC-SBM-003 挂起时审计无回执触发事务回滚")
    void rollback() {
        visible();
        var manager = mock(PlatformTransactionManager.class);
        var status = new SimpleTransactionStatus();
        when(manager.getTransaction(any())).thenReturn(status);
        var transaction = new TransactionTemplate(manager);
        when(db.update(contains("update submission.record"), any(Object[].class))).thenReturn(1);
        assertThrows(
                BizException.class,
                () -> transaction.executeWithoutResult(tx -> service.change(record, "hold", 2)));
        verify(audit).log(any());
        verify(manager).rollback(status);
        verify(manager, never()).commit(any());
    }
}

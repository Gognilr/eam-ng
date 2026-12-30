package com.plant.eam.report.app;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.api.BizException;
import com.plant.eam.report.api.TrialApi.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;

public abstract class FreezeScenarioFixture {
    private final UUID who = UUID.randomUUID(), owner = UUID.randomUUID(), id = UUID.randomUUID();
    private final LocalDate month = LocalDate.of(2026, 1, 1);
    private final JdbcTemplate store = mock(JdbcTemplate.class);
    private final TrialService trial =
            spy(new TrialService(store, null, null, null, null, null, null, null, null, null));

    protected final void verifyLockPeriod() {
        doReturn(who).when(trial).actor("monthly:edit");
        doNothing().when(trial).check(who, owner, "M", "D", true);
        doReturn(List.of())
                .doReturn(List.of(new ManualEntry(id, 1, who, null, false, null)))
                .when(trial)
                .manual(month, owner, "M", "D");
        trial.lock(month, owner, "M", "D", Map.of());
        assertThrows(BizException.class, () -> trial.lock(month, owner, "M", "D", Map.of()));
        verify(store, times(1))
                .update(
                        contains("insert into report.period_lock"),
                        eq(month),
                        eq(owner),
                        eq("M"),
                        eq("D"),
                        eq(who));
    }

    protected final void verifyAuthorization() {
        var a =
                new Fact(
                        "CLOSED", id, null, owner, null, "M", "D", "A", "v1", null, null, null,
                        "工单", null);
        var b =
                new Fact(
                        "CLOSED", id, null, owner, null, "M", "D", "A", "v2", null, null, null,
                        "工单", null);
        assertTrue(MonthlyReports.containsOriginals(Map.of(a.key(), a), Map.of(b.key(), b)));
        assertFalse(MonthlyReports.containsOriginals(Map.of(a.key(), a), Map.of()));
    }

    protected final void verifyRevoked() {
        var scope = mock(DataScopeChecker.class);
        doReturn(who).when(trial).actor("monthly:view");
        doThrow(ReportDesk.missing()).when(scope).requireRead("MONTHLY_REPORT", id);
        var monthly =
                new MonthlyReports(
                        store, null, trial, null, scope, null, null, null, null, null, null, null,
                        null, null);
        assertThrows(BizException.class, () -> monthly.download(id, "pdf"));
        verifyNoInteractions(store);
    }
}

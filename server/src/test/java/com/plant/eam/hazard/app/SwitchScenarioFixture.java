package com.plant.eam.hazard.app;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.feature.api.ModuleToggled;
import com.plant.eam.inspection.api.RiskCheckPlanApi;
import java.time.*;
import java.util.UUID;
import org.junit.jupiter.api.*;

public abstract class SwitchScenarioFixture {
    protected final void verifySwitches() {
        var plans = mock(RiskCheckPlanApi.class);
        var modules = mock(ModuleStatusApi.class);
        var switches = new PreventionSwitches(modules, plans);
        var actor = UUID.randomUUID();
        var now = OffsetDateTime.now(Clock.systemUTC());
        var stop = new ModuleToggled("hazard.risk", false, actor, now);
        switches.changed(stop);
        verify(plans).pauseRisk(true, actor);
        when(modules.isEnabled("hazard.risk")).thenReturn(true);
        switches.changed(new ModuleToggled("hazard.act", false, actor, now));
        switches.changed(stop);
        switches.changed(new ModuleToggled("hazard.risk", true, actor, now));
        verify(plans).pauseRisk(false, actor);
        verifyNoMoreInteractions(plans);
    }
}

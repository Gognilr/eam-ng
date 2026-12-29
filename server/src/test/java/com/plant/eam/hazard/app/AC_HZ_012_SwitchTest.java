package com.plant.eam.hazard.app;

import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
import com.plant.eam.inspection.api.RiskCheckPlanApi;
import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.feature.api.ModuleToggled;
import java.util.UUID;
import java.time.*;
import org.junit.jupiter.api.*;

class AC_HZ_012_SwitchTest {
    @Test @DisplayName("AC-HZ-012 开关按当前事实暂停和恢复，迟到事件与积分开关不影响巡检")
    void switches(){
        var plans=mock(RiskCheckPlanApi.class);
        var modules=mock(ModuleStatusApi.class);
        var switches=new PreventionSwitches(modules,plans);
        var actor=UUID.randomUUID();
        var now=OffsetDateTime.now(Clock.systemUTC());
        var stop=new ModuleToggled("hazard.risk",false,actor,now);
        switches.changed(stop);
        verify(plans).pauseRisk(true,actor);
        when(modules.isEnabled("hazard.risk")).thenReturn(true);
        switches.changed(new ModuleToggled("hazard.act",false,actor,now));
        switches.changed(stop);
        switches.changed(new ModuleToggled("hazard.risk",true,actor,now));
        verify(plans).pauseRisk(false,actor);
        verifyNoMoreInteractions(plans);
    }
}

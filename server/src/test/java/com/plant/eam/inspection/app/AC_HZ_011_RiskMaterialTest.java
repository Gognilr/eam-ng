package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.api.PlanModel.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.common.api.BizException;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_HZ_011_RiskMaterialTest {
    @Test @DisplayName("AC-HZ-011 续排仍核设备和原项，重名、跨设备和停用不能替代")
    void matchedSnapshot() {
        var machine=UUID.randomUUID();
        var check=UUID.randomUUID();
        var definition=mock(CheckDefinition.class);
        when(definition.enabled()).thenReturn(true);
        when(definition.name()).thenReturn("观察密封");
        var item=new CheckItem(check,1,machine,null,null,true,definition);
        var snapshot=new TaskSnapshot(null,null,List.of(new TaskChecks(machine,null,List.of(item))),null,List.of());
        assertDoesNotThrow(()->TaskMaterial.requireRisk(snapshot,machine,check,"观察密封"));
        assertThrows(BizException.class,()->TaskMaterial.requireRisk(snapshot,UUID.randomUUID(),check,"观察密封"));
        assertThrows(BizException.class,()->TaskMaterial.requireRisk(snapshot,machine,UUID.randomUUID(),"观察密封"));
        assertThrows(BizException.class,()->TaskMaterial.requireRisk(snapshot,machine,check,"观察接地"));
        when(definition.enabled()).thenReturn(false);
        assertThrows(BizException.class,()->TaskMaterial.requireRisk(snapshot,machine,check,"观察密封"));
    }
}

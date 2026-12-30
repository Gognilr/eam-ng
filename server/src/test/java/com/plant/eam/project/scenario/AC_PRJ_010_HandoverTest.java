package com.plant.eam.project.scenario;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.project.app.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_PRJ_010_HandoverTest {
    final EquipmentHandoverApi ledger = mock(EquipmentHandoverApi.class);
    final UUID project = UUID.randomUUID(), old = UUID.randomUUID(), item = UUID.randomUUID();

    @Test
    @DisplayName("AC-PRJ-010 未确认不允许建档，确认后只使用原草稿建档安装")
    void draft() {
        var row = new com.plant.eam.project.api.Turnaround.NewAsset();
        row.input = new EquipmentCreateRequest();
        assertThrows(BizException.class, () -> Handover.create(ledger, project, row));
        verifyNoInteractions(ledger);
        row.confirmedBy = UUID.randomUUID();
        when(ledger.createFromHandover(project, row.input))
                .thenReturn(new EquipmentCreatedRef(old, "EQ-10", 0));
        Handover.create(ledger, project, row);
        assertEquals(old, row.equipment);
        assertThrows(BizException.class, () -> Handover.create(ledger, project, row));
        verify(ledger).createFromHandover(project, row.input);
    }

    @Test
    @DisplayName("AC-PRJ-011 更新项目只能申请项目中的旧设备且不能重复")
    void scrap() {
        var f = new ProjectFile();
        f.type = "RENEWAL";
        f.id = project;
        f.equipment = old;
        var files = new com.plant.eam.project.api.Turnaround.Dossier();
        when(ledger.requestScrap(project, old, "替换")).thenReturn(item);
        assertThrows(
                BizException.class,
                () -> Handover.retire(ledger, f, files, UUID.randomUUID(), "替换"));
        Handover.retire(ledger, f, files, old, "替换");
        assertEquals(item, files.retired.get(old));
        assertThrows(BizException.class, () -> Handover.retire(ledger, f, files, old, "替换"));
        verify(ledger).requestScrap(project, old, "替换");
    }
}

package com.plant.eam.moc.scenario;

import static org.junit.jupiter.api.Assertions.*;

import com.plant.eam.moc.domain.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_MOC_001_ImplementationTest {
    static final LocalDate DAY = LocalDate.of(2026, 12, 1);

    @Test
    @DisplayName("AC-MOC-001 SIS 判重大，HAZOP 与双领导会签")
    void sis() throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        try (var input = getClass().getResourceAsStream("/db/seed/default/rule/MOC_LEVEL.json")) {
            var first = json.readTree(input).get(0).path("content").path("rows").get(0);
            assertEquals("moc.affectsSis", first.path("condition").path("fact").asString());
            assertEquals("MAJOR", first.path("outputs").path("level").asString());
            assertEquals("HAZOP", first.path("outputs").path("assessMethod").asString());
        }
        try (var input =
                getClass().getResourceAsStream("/db/seed/default/approval/flows/MOC_MAJOR.json")) {
            var leaders = json.readTree(input).get(0).path("content").path("nodes").get(4);
            assertEquals("ALL", leaders.path("multiMode").asString());
            assertTrue(leaders.path("signatureRequired").asBoolean());
            assertEquals("VGM_EQUIP", leaders.path("approvers").get(0).path("dutyCode").asString());
            assertEquals("VGM_PROD", leaders.path("approvers").get(1).path("dutyCode").asString());
        }
    }

    @Test
    @DisplayName("AC-MOC-002 关联工单必须关闭，不接受人工完成")
    void work() {
        assertFalse(MocRules.complete("WO", true, false));
        assertTrue(MocRules.complete("WO", false, true));
        assertFalse(MocRules.complete(null, false, true));
    }

    @Test
    @DisplayName("AC-MOC-003 来源和联锁对象均须一致且批准生效")
    void interlock() {
        var id = UUID.randomUUID();
        assertFalse(MocRules.permits("IMPLEMENTING", false, null, DAY, id, id));
        assertFalse(MocRules.permits("IMPLEMENTING", true, null, DAY, id, UUID.randomUUID()));
        assertTrue(MocRules.permits("IMPLEMENTING", true, null, DAY, id, id));
    }

    @Test
    @DisplayName("AC-MOC-004 项目不能用评估或审批中状态开工")
    void pending() {
        assertFalse(MocRules.permits("APPROVING", true, null, DAY, null, null));
    }

    @Test
    @DisplayName("AC-MOC-005 到期不放行，恢复凭据不可省略")
    void expiry() {
        assertFalse(MocRules.permits("CLOSED", true, DAY.minusDays(1), DAY, null, null));
        assertThrows(RuntimeException.class, () -> MocRules.restore("EXPIRED_PENDING", " "));
        assertDoesNotThrow(() -> MocRules.restore("EXPIRED_PENDING", "拆回原件"));
    }

    @Test
    @DisplayName("AC-MOC-006 关闭动作与设备履历绑定，换实物不复用原证")
    void history() {
        var id = UUID.randomUUID();
        var equipment = UUID.randomUUID();
        var revision = UUID.randomUUID();
        var a = MocRules.event(id, equipment, revision, "试验", "2026-12-01T12:00:00+08:00");
        assertEquals("MODIFICATION", a.payload().path("eventType").asString());
        assertNotEquals(
                a,
                MocRules.event(id, UUID.randomUUID(), revision, "试验", "2026-12-01T12:00:00+08:00"));
    }
}

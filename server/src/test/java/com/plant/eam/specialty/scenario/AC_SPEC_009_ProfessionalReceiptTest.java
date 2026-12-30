package com.plant.eam.specialty.scenario;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.moc.api.MocApi;
import com.plant.eam.moc.api.MocApi.CreateMocCmd;
import com.plant.eam.moc.api.MocApi.MocStatus;
import com.plant.eam.specialty.api.ProfessionalModel.*;
import com.plant.eam.specialty.app.ComplianceStore;
import com.plant.eam.specialty.app.SettingActions;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;

class AC_SPEC_009_ProfessionalReceiptTest {
    final JdbcTemplate db = mock(JdbcTemplate.class);
    final MocApi changes = mock(MocApi.class);
    final DataScopeChecker scope = mock(DataScopeChecker.class);
    final CurrentUser actor =
            new CurrentUser(
                    UUID.randomUUID(),
                    "虚构申请人",
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    false,
                    List.of());
    final SettingActions service =
            new SettingActions(
                    null,
                    mock(ComplianceStore.class),
                    db,
                    changes,
                    null,
                    null,
                    null,
                    null,
                    null,
                    scope);
    final SpecFile f = new SpecFile();
    final SpecInput command = new SpecInput();

    @BeforeEach
    void plan() {
        f.id = UUID.randomUUID();
        f.version = 7;
        f.setting = "原值";
        command.note = "模拟变更";
        command.setting = "拟定值";
    }

    @Test
    @DisplayName("AC-SPEC-009 建立真实来源命令，草稿与过期版本均不得改变联锁定值")
    void source() {
        var origin = new CreateMocCmd("INTERLOCK", f.id, 7);
        var moc = UUID.randomUUID();
        when(changes.createFromSource(origin)).thenReturn(moc);
        when(changes.status(moc, origin, f.id))
                .thenReturn(new MocStatus(moc, 0, "DRAFT", null, false, false, "模拟变更单"));
        service.apply(f, "request-change", command, actor);
        assertEquals("原值", f.setting);
        assertEquals("拟定值", f.proposed);
        assertTrue(f.pending);
        assertEquals(moc, f.moc);
        assertEquals(7, f.originVersion.intValue());
        command.mocVersion = 0;
        assertThrows(BizException.class, () -> service.apply(f, "apply-change", command, actor));
        when(changes.status(moc, origin, f.id))
                .thenReturn(new MocStatus(moc, 4, "IMPLEMENTING", "L", true, false, "模拟变更单"));
        assertThrows(BizException.class, () -> service.apply(f, "apply-change", command, actor));
        command.mocVersion = 4;
        assertThrows(BizException.class, () -> service.apply(f, "apply-change", command, actor));
        assertEquals("原值", f.setting);
        when(db.queryForObject(
                        anyString(),
                        eq(Boolean.class),
                        eq(f.id),
                        eq(7),
                        eq("原值"),
                        eq("拟定值"),
                        eq("模拟变更")))
                .thenReturn(true);
        service.apply(f, "apply-change", command, actor);
        assertEquals("拟定值", f.setting);
        assertEquals("模拟变更单", f.mocNumber);
        assertFalse(f.pending);
        assertEquals(4, f.mocVersion.intValue());
        verify(changes, times(1)).createFromSource(origin);
    }

    @Test
    @DisplayName("AC-SPEC-009 越界时不生成变更，继保执行后同人不能核对生效")
    void deny() {
        doThrow(new BizException(com.plant.eam.common.CommonErrors.NOT_FOUND))
                .when(scope)
                .requireWrite("INTERLOCK", f.id);
        assertThrows(BizException.class, () -> service.apply(f, "request-change", command, actor));
        verifyNoInteractions(changes);
        f.approval = UUID.randomUUID();
        f.proposed = command.setting;
        service.apply(f, "execute", command, actor);
        assertThrows(BizException.class, () -> service.apply(f, "verify", command, actor));
        assertEquals("原值", f.setting);
    }
}

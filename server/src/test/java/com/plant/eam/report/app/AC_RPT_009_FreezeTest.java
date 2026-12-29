package com.plant.eam.report.app;

import java.time.*;
import java.util.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.report.api.TrialApi.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AC_RPT_009_FreezeTest {
    private final UUID who=UUID.randomUUID(),owner=UUID.randomUUID(),id=UUID.randomUUID();
    private final LocalDate month=LocalDate.of(2026,1,1);
    private final JdbcTemplate store=mock(JdbcTemplate.class);
    private final TrialService trial=spy(new TrialService(store,null,null,null,null,null,null,null,null,null));

    @Test @DisplayName("AC-RPT-009 空期间也写期间锁，跨事务迟到的补录使冻结失败")
    void lockPeriod(){
        doReturn(who).when(trial).actor("monthly:edit");
        doNothing().when(trial).check(who,owner,"M","D",true);
        doReturn(List.of()).doReturn(List.of(new ManualEntry(id,1,who,null,false,null)))
            .when(trial).manual(month,owner,"M","D");
        trial.lock(month,owner,"M","D",Map.of());
        assertThrows(BizException.class,()->trial.lock(month,owner,"M","D",Map.of()));
        verify(store,times(1)).update(contains("insert into report.period_lock"),eq(month),eq(owner),eq("M"),eq("D"),eq(who));
    }
    @Test @DisplayName("AC-RPT-002 历史原件撤权拒绝读取，变化保留相同原件时可对比")
    void authorization(){
        var a=new Fact("CLOSED",id,null,owner,null,"M","D","A","v1",null,null,null,"工单",null);
        var b=new Fact("CLOSED",id,null,owner,null,"M","D","A","v2",null,null,null,"工单",null);
        assertTrue(MonthlyReports.containsOriginals(Map.of(a.key(),a),Map.of(b.key(),b)));
        assertFalse(MonthlyReports.containsOriginals(Map.of(a.key(),a),Map.of()));
    }
    @Test @DisplayName("AC-RPT-002 越界下载不得读取归档或调用打印")
    void revoked(){
        var scope=mock(DataScopeChecker.class);
        doReturn(who).when(trial).actor("monthly:view");
        doThrow(ReportDesk.missing()).when(scope).requireRead("MONTHLY_REPORT",id);
        var monthly=new MonthlyReports(store,null,trial,null,scope,null,null,null,null,null,null,null,null,null);
        assertThrows(BizException.class,()->monthly.download(id,"pdf"));
        verifyNoInteractions(store);
    }
}

package com.plant.eam.contractor.app;

import static org.junit.jupiter.api.Assertions.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.rule.api.RuleMatchesApi.Matches;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_HZ_008_ViolationPointsTest {
    @Test @DisplayName("AC-HZ-008 分值由承包商按命中规则计算，已发布无命中不代用字典")
    void points(){
        var version=UUID.randomUUID();
        assertEquals(6,QualificationLedger.score(Optional.empty(),6));
        assertEquals(12,QualificationLedger.score(Optional.of(new Matches(version,List.of(Map.of("points",12)))),6));
        assertThrows(BizException.class,()->QualificationLedger.score(Optional.of(new Matches(version,List.of())),6));
        assertThrows(BizException.class,()->QualificationLedger.score(Optional.empty(),null));
        assertThrows(BizException.class,()->QualificationLedger.score(Optional.empty(),0));
    }
}

package com.plant.eam.contractor.app;

import static org.junit.jupiter.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.rule.api.RuleMatchesApi.Matches;
import java.util.*;
import org.junit.jupiter.api.*;

public abstract class ViolationPointsScenarioFixture {
    protected final void verifyPoints() {
        var version = UUID.randomUUID();
        assertEquals(6, QualificationLedger.score(Optional.empty(), 6));
        assertEquals(
                12,
                QualificationLedger.score(
                        Optional.of(new Matches(version, List.of(Map.of("points", 12)))), 6));
        assertThrows(
                BizException.class,
                () -> QualificationLedger.score(Optional.of(new Matches(version, List.of())), 6));
        assertThrows(BizException.class, () -> QualificationLedger.score(Optional.empty(), null));
        assertThrows(BizException.class, () -> QualificationLedger.score(Optional.empty(), 0));
    }
}

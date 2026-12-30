package com.plant.eam.permit.scenario;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.permit.api.PermitModel.*;
import com.plant.eam.permit.app.*;
import com.plant.eam.specialty.api.EnergyApi.EnergyFile;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_PERMIT_013_IsolationTest {
    private final Instant time = Instant.parse("2026-12-29T02:00:00Z");
    private final UUID id = UUID.randomUUID();

    private PermitLog event(String action, String target) {
        var input =
                new PermitInput(
                        UUID.randomUUID(),
                        0,
                        target,
                        "虚构现场记录",
                        "PASS",
                        null,
                        null,
                        null,
                        time,
                        null,
                        List.of(),
                        null,
                        null,
                        null,
                        null,
                        false,
                        null);
        return new PermitLog(
                input.operation(),
                action,
                id,
                id,
                null,
                time,
                UUID.randomUUID(),
                id,
                input,
                1,
                "PASS");
    }

    private PermitFile file() {
        var f = new PermitFile();
        f.plan = mock(PermitPlan.class);
        f.status = "CLOSED";
        when(f.plan.documents()).thenReturn(List.of(id));
        when(f.plan.points())
                .thenReturn(List.of(new PermitPoint("P", "切断", "验电", "C", "POWER", id)));
        f.history.add(event("lock", "P"));
        return f;
    }

    @Test
    @DisplayName("AC-PERMIT-013 两票共用隔离，关票、解除授权、摘锁、逐点复核和送电逐一核对")
    void shared() {
        var store = mock(PermitStore.class);
        var energy = new EnergyFile();
        energy.id = id;
        var gate = new WorkPermitGate(store, null, null, null, null, null, null);
        var a = file();
        var b = file();
        b.status = "UNFINISHED";
        when(store.contact(energy)).thenReturn(List.of(a, b));
        a.history.add(event("authorize", ""));
        assertFalse(gate.released(energy, false));
        b.status = "CLOSED";
        assertFalse(gate.released(energy, false));
        b.history.add(event("authorize", ""));
        assertTrue(gate.released(energy, false));
        assertFalse(gate.released(energy, true));
        a.history.add(event("personal-lock", id.toString()));
        for (var f : List.of(a, b)) {
            f.history.add(event("release", "P"));
            f.history.add(event("review-release", "P"));
        }
        assertFalse(gate.released(energy, true));
        a.history.add(event("unlock", id.toString()));
        assertTrue(gate.released(energy, true));
        b.frozen = true;
        assertFalse(gate.released(energy, true));
    }

    @Test
    @DisplayName("AC-PERMIT-013 只有复核、缺实际解锁，或试车无结果，不得报完工")
    void incompleteTrial() {
        var f = file();
        f.history.add(event("authorize", ""));
        f.history.add(event("review-release", "P"));
        assertFalse(com.plant.eam.permit.domain.PermitHistory.actual(f));
        f.history.add(event("release", "P"));
        f.history.add(event("review-release", "P"));
        f.history.add(event("released", ""));
        f.history.add(event("trial", ""));
        assertFalse(com.plant.eam.permit.domain.PermitHistory.freed(f));
        f.history.add(event("trial-result", ""));
        assertTrue(com.plant.eam.permit.domain.PermitHistory.freed(f));
    }
}

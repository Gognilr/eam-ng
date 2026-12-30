package com.plant.eam.maint.support;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.maint.spi.WorkEvidence.*;
import com.plant.eam.maint.spi.WorkFactSource;
import com.plant.eam.maint.spi.WorkFactSource.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

public abstract class WorkEvidenceFixture extends MaintFixture {
    // 这些用例逐类模拟外部依据。机旁真实来源见 AC_MAINT_014_SideMaterialTest。
    protected final WorkFactSource owner = mock(WorkFactSource.class);

    @MockitoBean(name = "materialSource")
    private WorkFactSource external;

    @MockitoBean(
            name = "workPermitGate",
            extraInterfaces = com.plant.eam.specialty.spi.RecoveryGate.class)
    private WorkFactSource permits;

    protected final UUID photo = UUID.randomUUID();
    protected final Map<Kind, UUID> refs = new EnumMap<>(Kind.class);
    protected UUID id;

    protected void supply() {
        // 原场景可以逐项撤回依据。许可与其他外部原件各自申报，正式核验器仍拒绝同一类的重复来源。
        var gates = EnumSet.of(Kind.START_GATE, Kind.RESUME_GATE, Kind.COMPLETE_GATE);
        delegate(permits, gates);
        delegate(external, EnumSet.complementOf(gates));
        when(owner.supports()).thenReturn(externalKinds());
        for (var kind : Kind.values()) refs.put(kind, UUID.randomUUID());
        when(owner.read(any(), any()))
                .thenAnswer(call -> Optional.of(fact(call.getArgument(0), call.getArgument(1))));
    }

    private void delegate(WorkFactSource provider, Set<Kind> kinds) {
        when(provider.supports())
                .thenAnswer(
                        call -> {
                            var supported = EnumSet.noneOf(Kind.class);
                            supported.addAll(owner.supports());
                            supported.retainAll(kinds);
                            return supported;
                        });
        when(provider.read(any(), any()))
                .thenAnswer(
                        call -> {
                            Kind kind = call.getArgument(0);
                            assertThat(kinds).contains(kind);
                            return owner.read(kind, call.getArgument(1));
                        });
    }

    protected Fact fact(Kind kind, Check check) {
        Value value =
                switch (kind) {
                    case QUALITY ->
                            new Quality(
                                    executionRound(check.order(), check.version()),
                                    List.of(),
                                    List.of());
                    case MATERIALS -> new Consumption(List.of());
                    case COST -> new Cost(new BigDecimal("20.40"));
                    case DOWNTIME -> new Downtime(12L);
                    case PHOTO -> new Photo(photo);
                    default -> new Confirmed();
                };
        return new Fact(
                kind,
                check,
                new Reference(refs.get(kind), Instant.EPOCH, Instant.parse("2100-01-01T00:00:00Z")),
                value);
    }

    protected void detachedPhoto() {
        detachedPhoto(id, photo);
    }

    protected Map<String, Object> completionBody() {
        Map<String, Object> payload =
                Map.of(
                        "record",
                        Map.of(
                                "part",
                                "泵体",
                                "mode",
                                "异响",
                                "cause",
                                "磨损",
                                "measure",
                                "更换",
                                "repairResult",
                                "FULL",
                                "techStatus",
                                "GOOD"));
        return payload;
    }

    protected EnumSet<Kind> externalKinds() {
        return EnumSet.complementOf(EnumSet.of(Kind.EXECUTOR, Kind.FEEDBACK, Kind.RESUME_GATE));
    }
}

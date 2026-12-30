package com.plant.eam.inspection.api;

import com.plant.eam.inspection.api.InspectionModel.*;
import jakarta.validation.constraints.*;
import java.time.OffsetDateTime;
import java.util.*;

public final class SwitchModel {
    private SwitchModel() {}

    public record SwitchCommand(
            @NotNull @PositiveOrZero Integer version,
            @NotNull UUID outgoing,
            @NotNull UUID incoming,
            @NotNull Integer outVersion,
            @NotNull Integer inVersion,
            @NotNull String beforeOut,
            @NotNull String beforeIn,
            @NotNull String afterOut,
            @NotNull String afterIn,
            UUID taskPointId,
            @Size(max = 32) String uid,
            @NotNull OffsetDateTime occurredAt)
            implements Strict {
        @Override
        public String toString() {
            return "主备切换确认";
        }
    }

    public record SwitchReceipt(
            UUID operationId,
            UUID personId,
            OffsetDateTime occurredAt,
            OffsetDateTime receivedAt,
            String timing,
            UUID outgoing,
            UUID incoming,
            String beforeOut,
            String beforeIn,
            String afterOut,
            String afterIn) {}

    public record SwitchTask(
            UUID id,
            int version,
            String name,
            String status,
            OffsetDateTime windowStart,
            OffsetDateTime windowEnd,
            UUID taskPointId,
            String checkpoint,
            boolean nfcRequired,
            List<EquipmentChoice> machines,
            SwitchReceipt receipt,
            List<String> availableActions) {}
}

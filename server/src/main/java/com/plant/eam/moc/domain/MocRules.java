package com.plant.eam.moc.domain;

import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import java.time.*;
import java.util.*;
import tools.jackson.databind.node.JsonNodeFactory;

public final class MocRules {
    private MocRules() {}

    public static boolean complete(String link, boolean recorded, boolean closed) {
        return link == null ? recorded : closed;
    }

    public static boolean permits(
            String status,
            boolean approved,
            LocalDate end,
            LocalDate day,
            UUID expected,
            UUID actual) {
        return approved
                && Set.of("IMPLEMENTING", "VERIFYING", "CLOSED").contains(status)
                && (end == null || !day.isAfter(end))
                && Objects.equals(expected, actual);
    }

    public static void restore(String status, String note) {
        if (!"EXPIRED_PENDING".equals(status) || note == null || note.isBlank())
            throw new BizException(CommonErrors.VERSION_CONFLICT);
    }

    public static Request event(UUID id, UUID equipment, UUID action, String title, String at) {
        return new Request(
                "MOC",
                id,
                action,
                equipment,
                WriteKind.EVENT,
                JsonNodeFactory.instance
                        .objectNode()
                        .put("title", title)
                        .put("eventType", "MODIFICATION")
                        .put("occurredAt", at));
    }
}

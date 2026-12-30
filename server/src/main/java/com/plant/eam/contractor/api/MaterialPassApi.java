package com.plant.eam.contractor.api;

import java.time.*;
import java.util.UUID;

public interface MaterialPassApi {
    record Repair(
            UUID workOrderId,
            String number,
            UUID actionId,
            UUID equipmentId,
            String equipmentCode,
            UUID installationId,
            UUID ownerOrgId,
            String specialty,
            UUID companyId,
            String company,
            String reason,
            String accessories,
            LocalDate expectedBack,
            UUID photoId,
            UUID actor) {}

    record Crossing(
            UUID passId,
            UUID moveId,
            UUID workOrderId,
            UUID actionId,
            UUID equipmentId,
            UUID installationId,
            UUID companyId,
            String direction,
            OffsetDateTime occurredAt,
            String serial,
            UUID guard) {}

    record Release(UUID id, String number, String status, boolean overdue) {}

    UUID createForOutsourceRepair(Repair source);

    Release get(UUID id);

    record Stopped(UUID passId, String status) {}

    boolean stopped(UUID passId, String status);

    Crossing original(UUID moveId);
}

package com.plant.eam.inspection.api;

import java.util.*;

public interface MaintenanceInspectionApi {
    boolean overlap(AnomalyModel.AnomalyRaised event);

    boolean repairRequested(UUID anomaly, UUID equipment);

    record Tag(int version, String name) {}

    Tag point(UUID id, UUID owner);

    boolean verify(UUID id, int version, UUID owner, String nfc, java.time.OffsetDateTime at);
}

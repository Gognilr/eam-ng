package com.plant.eam.knowledge.api;

import java.util.*;

public interface DocumentQueryApi {
    record DocumentRef(UUID id, String number, int revision, String title) {}

    List<DocumentRef> forEquipment(UUID equipmentId, UUID classId);

    DocumentRef original(UUID versionId);
}

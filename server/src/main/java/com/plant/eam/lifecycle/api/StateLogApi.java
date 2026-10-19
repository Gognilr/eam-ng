package com.plant.eam.lifecycle.api;

import java.util.List;
import java.util.UUID;

public interface StateLogApi {
    void append(StateLogEntry entry);

    List<StateLogEntry> forDocument(String docType, UUID docId);
}

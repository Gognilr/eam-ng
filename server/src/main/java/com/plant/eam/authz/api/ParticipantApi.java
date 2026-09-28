package com.plant.eam.authz.api;

import java.util.UUID;

public interface ParticipantApi {
    void add(String docType, UUID docId, UUID userId, String role);

    void remove(String docType, UUID docId, UUID userId, String role);
}

package com.plant.eam.authz.api;

import com.plant.eam.iam.api.UserRef;
import java.util.List;
import java.util.UUID;

public interface ParticipantApi {
    boolean isParticipant(String docType, UUID docId, UUID userId);

    void add(String docType, UUID docId, UUID userId, String role);

    void remove(String docType, UUID docId, UUID userId, String role);

    List<UserRef> users(String docType, UUID docId, String roleOrNull);
}

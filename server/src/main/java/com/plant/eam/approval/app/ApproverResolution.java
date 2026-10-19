package com.plant.eam.approval.app;

import com.plant.eam.iam.api.UserRef;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record ApproverResolution(
        List<UserRef> users,
        boolean nodeFallbackUsed,
        boolean administratorFallbackUsed,
        Map<UUID, UUID> delegatedFromUserIds) {
    public ApproverResolution {
        users = List.copyOf(users);
        delegatedFromUserIds = Map.copyOf(delegatedFromUserIds);
    }

    public ApproverResolution(
            List<UserRef> users, boolean nodeFallbackUsed, boolean administratorFallbackUsed) {
        this(users, nodeFallbackUsed, administratorFallbackUsed, Map.of());
    }
}

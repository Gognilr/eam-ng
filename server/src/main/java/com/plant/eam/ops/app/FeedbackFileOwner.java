package com.plant.eam.ops.app;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.file.spi.PrivateFileOwnerProvider;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class FeedbackFileOwner implements PrivateFileOwnerProvider {
    private final JdbcTemplate jdbc;
    private final ObjectProvider<PermissionApi> permissions;

    FeedbackFileOwner(JdbcTemplate jdbc, ObjectProvider<PermissionApi> permissions) {
        this.jdbc = jdbc;
        this.permissions = permissions;
    }

    public String docType() {
        return "OPS_FEEDBACK";
    }

    public boolean canAccess(UUID actorId, UUID ownerId) {
        if (actorId == null || ownerId == null) return false;
        var owners =
                jdbc.query(
                        "select user_id from sys.ops_feedback where id=?",
                        (rs, row) -> rs.getObject("user_id", UUID.class),
                        ownerId);
        return owners.size() == 1
                && (owners.getFirst().equals(actorId)
                        || permissions.getObject().has(actorId, "ops:feedback:handle"));
    }
}

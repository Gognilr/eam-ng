package com.plant.eam.imports.app;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.imports.ImportDef;
import com.plant.eam.file.spi.PrivateFileOwnerProvider;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class ImportPrivateOwner implements PrivateFileOwnerProvider {
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final ObjectProvider<ImportDef> definitions;

    ImportPrivateOwner(
            JdbcTemplate jdbc, PermissionApi permissions, ObjectProvider<ImportDef> definitions) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.definitions = definitions;
    }

    public String docType() {
        return "IMPORT_JOB";
    }

    public boolean canAccess(UUID actorId, UUID jobId) {
        var codes =
                jdbc.queryForList(
                        "select def_code from sys.imp_job where id=? and created_by=?",
                        String.class,
                        jobId,
                        actorId);
        if (codes.size() != 1) return false;
        var matches = definitions.stream().filter(d -> codes.getFirst().equals(d.code())).toList();
        return matches.size() == 1
                && !matches.getFirst().requiredPermissions().isEmpty()
                && matches.getFirst().requiredPermissions().stream()
                        .allMatch(p -> permissions.has(actorId, p));
    }
}

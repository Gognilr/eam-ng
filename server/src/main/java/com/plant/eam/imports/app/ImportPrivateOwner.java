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
    private final ImportIssueSource issues;

    ImportPrivateOwner(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            ObjectProvider<ImportDef> definitions,
            ImportIssueSource issues) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.definitions = definitions;
        this.issues = issues;
    }

    public String docType() {
        return "IMPORT_JOB";
    }

    @Override
    public boolean blocksRead(UUID actorId, UUID jobId) {
        return jdbc
                .query(
                        "select def_code,source_sha256,error_rows from sys.imp_job where id=? and created_by=?",
                        (rs, n) -> {
                            var code = rs.getString(1);
                            var matches =
                                    definitions.stream()
                                            .filter(d -> code.equals(d.code()))
                                            .toList();
                            return matches.size() != 1
                                    || !issues.review(
                                                    matches.getFirst(),
                                                    actorId,
                                                    jobId,
                                                    rs.getString(2),
                                                    rs.getInt(3))
                                            .readable();
                        },
                        jobId,
                        actorId)
                .stream()
                .findFirst()
                .orElse(true);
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

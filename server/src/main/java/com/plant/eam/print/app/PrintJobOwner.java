package com.plant.eam.print.app;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.file.spi.PrivateFileOwnerProvider;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
class PrintJobOwner implements PrivateFileOwnerProvider {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ObjectProvider<DataScopeChecker> scope;

    PrintJobOwner(JdbcTemplate jdbc, ObjectMapper mapper, ObjectProvider<DataScopeChecker> scope) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.scope = scope;
    }

    public String docType() {
        return "PRINT_JOB";
    }

    public boolean canAccess(UUID actorId, UUID jobId) {
        if (actorId == null) return false;
        var matches =
                jdbc.query(
                        "select t.doc_type,j.doc_ids from sys.prt_job j join sys.prt_template t on t.code=j.template_code where j.id=? and j.created_by=?",
                        (rs, row) -> Map.entry(rs.getString("doc_type"), rs.getString("doc_ids")),
                        jobId,
                        actorId);
        if (matches.size() != 1) return false;
        var match = matches.getFirst();
        for (var doc : mapper.readTree(match.getValue()))
            if (!scope.getObject().canRead(match.getKey(), UUID.fromString(doc.asString())))
                return false;
        return true;
    }
}

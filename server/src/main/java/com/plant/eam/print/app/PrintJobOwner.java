package com.plant.eam.print.app;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.file.spi.PrivateFileOwnerProvider;
import com.plant.eam.print.api.LabelFields;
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
    private final ObjectProvider<PrintService> print;

    PrintJobOwner(
            JdbcTemplate jdbc,
            ObjectMapper mapper,
            ObjectProvider<DataScopeChecker> scope,
            ObjectProvider<PrintService> print) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.scope = scope;
        this.print = print;
    }

    public String docType() {
        return "PRINT_JOB";
    }

    public boolean canAccess(UUID actorId, UUID jobId) {
        if (actorId == null) return false;
        var matches =
                jdbc.query(
                        "select j.template_code,t.doc_type,j.doc_ids from sys.prt_job j join sys.prt_template t on t.code=j.template_code where j.id=? and j.created_by=?",
                        (rs, row) ->
                                new Source(
                                        rs.getString("template_code"),
                                        rs.getString("doc_type"),
                                        rs.getString("doc_ids")),
                        jobId,
                        actorId);
        if (matches.size() != 1) return false;
        var match = matches.getFirst();
        var ids = mapper.readTree(match.ids());
        if (!ids.isArray() || ids.isEmpty()) return false;
        for (var doc : ids) {
            UUID id = UUID.fromString(doc.asString());
            if (!scope.getObject().canRead(match.type(), id)) return false;
            if (LabelFields.isLabel(match.template())
                    && !print.getObject()
                            .labelReadable(actorId, match.template(), match.type(), id))
                return false;
        }
        return true;
    }

    private record Source(String template, String type, String ids) {}
}

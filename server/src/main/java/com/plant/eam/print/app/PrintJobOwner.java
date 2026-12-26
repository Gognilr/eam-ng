package com.plant.eam.print.app;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.file.spi.PrivateFileOwnerProvider;
import com.plant.eam.print.api.LabelFields;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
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
    private final ParamApi parameters;
    private final Clock clock;

    PrintJobOwner(
            JdbcTemplate jdbc,
            ObjectMapper mapper,
            ObjectProvider<DataScopeChecker> scope,
            ObjectProvider<PrintService> print,
            ParamApi parameters,
            Clock clock) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.scope = scope;
        this.print = print;
        this.parameters = parameters;
        this.clock = clock;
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

    // Q-677：只在文件读取时检查期限。生成中的绑定和历史任务查询仍走 canAccess。
    @Override
    public boolean blocksRead(UUID actorId, UUID jobId) {
        var finished =
                jdbc.queryForList(
                        """
                        select finished_at from sys.prt_job
                        where id=? and created_by=? and status='DONE'
                          and file_id is not null and finished_at is not null
                        """,
                        OffsetDateTime.class,
                        jobId,
                        actorId);
        if (finished.size() != 1) return true;
        int days;
        try {
            days = parameters.requiredInteger("print.pdf.download-days");
        } catch (BizException invalidParameter) {
            return true;
        }
        var age = Duration.between(finished.getFirst().toInstant(), clock.instant());
        return days <= 0 || age.isNegative() || age.compareTo(Duration.ofDays(days)) >= 0;
    }

    private record Source(String template, String type, String ids) {}
}

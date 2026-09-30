package com.plant.eam.audit.app;

import com.plant.eam.audit.api.AuditUsageApi;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AuditUsageService implements AuditUsageApi {
    private final JdbcTemplate jdbc;

    AuditUsageService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public List<OperationCount> operationCounts(OffsetDateTime from, OffsetDateTime to) {
        if (from == null || to == null || !from.isBefore(to))
            throw new IllegalArgumentException("统计时间窗无效");
        return jdbc.query(
                "select module_code,action,count(*) as total from sys.aud_log where category='OPERATION' and logged_at>=? and logged_at<? group by module_code,action order by module_code,action",
                (rs, row) ->
                        new OperationCount(
                                rs.getString("module_code"),
                                rs.getString("action"),
                                rs.getLong("total")),
                from,
                to);
    }
}

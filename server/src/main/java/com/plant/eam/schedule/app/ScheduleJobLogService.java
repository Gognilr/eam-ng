package com.plant.eam.schedule.app;

import com.plant.eam.common.Ids;
import com.plant.eam.schedule.api.ScheduleJobView;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ScheduleJobLogService {

    private static final int MAX_LIST_LIMIT = 500; // hardcode-ok: 防止运维查询一次读取过多执行日志

    private final JdbcTemplate jdbcTemplate;
    private final Ids ids;
    private final Clock clock;

    ScheduleJobLogService(JdbcTemplate jdbcTemplate, Ids ids, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    UUID start(String jobCode, boolean manual) {
        UUID id = ids.newId();
        jdbcTemplate.update(
                "insert into sys.sch_job_log (id, job_code, started_at, status, manual) values (?, ?, ?, 'RUNNING', ?)",
                id,
                jobCode,
                OffsetDateTime.now(clock),
                manual);
        return id;
    }

    @Transactional
    void finish(UUID id, String status, Integer items, String message) {
        if (!List.of("OK", "FAILED", "SKIPPED").contains(status)) {
            throw new IllegalArgumentException("无效的定时任务状态");
        }
        jdbcTemplate.update(
                "update sys.sch_job_log set finished_at = ?, status = ?, items = ?, message = ? where id = ? and status = 'RUNNING'",
                OffsetDateTime.now(clock),
                status,
                items,
                message,
                id);
    }

    @Transactional(readOnly = true)
    List<ScheduleJobView> list(String jobCode, int limit) {
        if (limit < 1 || limit > MAX_LIST_LIMIT) {
            throw new IllegalArgumentException("任务记录条数超出范围");
        }
        return jdbcTemplate.query(
                "select id, job_code, started_at, finished_at, status, items, message, manual from sys.sch_job_log where (?::varchar is null or job_code = ?) order by started_at desc, id desc limit ?",
                (rs, rowNum) ->
                        new ScheduleJobView(
                                rs.getObject("id", UUID.class),
                                rs.getString("job_code"),
                                rs.getObject("started_at", OffsetDateTime.class),
                                rs.getObject("finished_at", OffsetDateTime.class),
                                rs.getString("status"),
                                (Integer) rs.getObject("items"),
                                rs.getString("message"),
                                rs.getBoolean("manual")),
                jobCode,
                jobCode,
                limit);
    }
}

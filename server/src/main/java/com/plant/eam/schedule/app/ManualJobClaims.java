package com.plant.eam.schedule.app;

import com.plant.eam.common.security.AuthorityProvider;
import java.time.*;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ManualJobClaims {
    private final JdbcTemplate jdbc;
    private final AuthorityProvider authority;
    private final Clock clock;
    private final ScheduleJobLogService logs;

    ManualJobClaims(
            JdbcTemplate jdbc,
            AuthorityProvider authority,
            Clock clock,
            ScheduleJobLogService logs) {
        this.jdbc = jdbc;
        this.authority = authority;
        this.clock = clock;
        this.logs = logs;
    }

    @Transactional
    StartedExecution startExecution(String jobCode, boolean recurring) {
        var claim = recurring ? consume(jobCode) : new Claim(false, true);
        return new StartedExecution(logs.start(jobCode, claim.manual()), claim.allowed());
    }

    private Claim consume(String jobCode) {
        var requests =
                jdbc.query(
                        "select id,actor_id from sys.sch_manual_request where job_code=? and status='PENDING' for update",
                        (rs, row) ->
                                new Request(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("actor_id", UUID.class)),
                        jobCode);
        if (requests.isEmpty()) return new Claim(false, true);
        var request = requests.getFirst();
        jdbc.update(
                "update sys.sch_manual_request set status='CONSUMED',consumed_at=?,updated_at=?,version=version+1 where id=?",
                OffsetDateTime.now(clock),
                OffsetDateTime.now(clock),
                request.id());
        return new Claim(
                true, authority.snapshot(request.actor()).permissions().contains("ops:job:run"));
    }

    record Claim(boolean manual, boolean allowed) {}

    record StartedExecution(UUID logId, boolean allowed) {}

    private record Request(UUID id, UUID actor) {}
}

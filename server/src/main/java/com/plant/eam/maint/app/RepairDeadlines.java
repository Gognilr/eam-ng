package com.plant.eam.maint.app;

import com.github.kagkarlsson.scheduler.task.helper.*;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.notify.api.*;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
@NoDataScope(reason = "B04 §11 后台只处理当前提交轮次已到期的工单，逐单加锁，经通知规则投递")
class RepairDeadlines {
    private final JdbcTemplate db;
    private final NotifyApi notify;
    private final Clock clock;
    private final TransactionTemplate transaction;

    RepairDeadlines(
            JdbcTemplate db, NotifyApi notify, Clock clock, PlatformTransactionManager manager) {
        this.db = db;
        this.notify = notify;
        this.clock = clock;
        this.transaction = new TransactionTemplate(manager);
    }

    @Bean
    RecurringTask<Void> maintenanceSlaCheck() {
        // hardcode-ok: B04 §11 固定五分钟调度，实际时限来自本单提交时规则。
        return Tasks.recurring("maint.sla-check", Schedules.fixedDelay(Duration.ofMinutes(5)))
                .execute((instance, context) -> scan());
    }

    void scan() {
        var ids =
                db.queryForList(
                        """
                select id from maint.work_order where submitted_at is not null
                  and status in ('PENDING_TERRITORY','PENDING_EVALUATION','PENDING_APPROVAL','PENDING_DISPATCH',
                    'PENDING_TAKE','PREPARING','IN_PROGRESS','SUSPENDED')
                  and (case when taken_at is null then least(response_due_at,finish_due_at) else finish_due_at end)
                      <= cast(? as timestamptz)+make_interval(mins=>coalesce(remind_before_min,0))
                order by id
                """,
                        UUID.class,
                        OffsetDateTime.now(clock));
        RuntimeException failure = null;
        for (var id : ids) {
            try {
                transaction.executeWithoutResult(tx -> process(id));
            } catch (RuntimeException error) {
                if (failure == null) failure = error;
            }
        }
        if (failure != null) throw failure;
    }

    private void process(UUID id) {
        db.query(
                """
                select w.*,a.version as submit_version,a.pause_stops_clock
                from maint.work_order w join lateral
                  (select version,pause_stops_clock from maint.wo_action
                   where wo_id=w.id and action='submit' and from_state='DRAFT' order by version desc limit 1) a on true
                where w.id=? and w.submitted_at is not null
                  and w.status in ('PENDING_TERRITORY','PENDING_EVALUATION','PENDING_APPROVAL','PENDING_DISPATCH',
                    'PENDING_TAKE','PREPARING','IN_PROGRESS','SUSPENDED')
                for update of w
                """,
                r -> {
                    if ("SUSPENDED".equals(r.getString("status"))
                            && !Boolean.FALSE.equals(r.getObject("pause_stops_clock"))) return;
                    var facts = new LinkedHashMap<String, Object>();
                    facts.put("ownerOrgId", r.getObject("owner_org_id", UUID.class));
                    var target = r.getObject("exec_org_id", UUID.class);
                    if (target != null) facts.put("execOrgId", target);
                    var lead = r.getObject("remind_before_min", Integer.class);
                    int version = r.getInt("submit_version");
                    if (r.getObject("taken_at") == null)
                        publish(
                                id,
                                version,
                                "RESPONSE",
                                r.getObject("response_due_at", OffsetDateTime.class),
                                lead,
                                facts);
                    publish(
                            id,
                            version,
                            "COMPLETION",
                            r.getObject("finish_due_at", OffsetDateTime.class),
                            lead,
                            facts);
                },
                id);
    }

    private void publish(
            UUID id,
            int version,
            String subject,
            OffsetDateTime due,
            Integer lead,
            Map<String, Object> facts) {
        var now = OffsetDateTime.now(clock);
        if (due == null
                || !now.isAfter(due) && (lead == null || now.isBefore(due.minusMinutes(lead))))
            return;
        var phase = now.isAfter(due) ? "overdue" : "warning";
        var ids =
                db.queryForList(
                        """
                insert into maint.wo_sla_notice(wo_id,submit_version,subject,due_at,phase,requested_at)
                values(?,?,?,?,?,?) on conflict do nothing returning id
                """,
                        UUID.class,
                        id,
                        version,
                        subject,
                        due,
                        phase,
                        now);
        if (ids.isEmpty()) return;
        facts.put("subject", subject);
        notify.publishEvent(
                new NotifyEventCommand(
                        ids.getFirst(), "maint.work-order.sla-" + phase, facts, "WO", id));
    }
}

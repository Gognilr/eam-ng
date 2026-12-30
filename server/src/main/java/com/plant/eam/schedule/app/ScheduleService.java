package com.plant.eam.schedule.app;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import com.github.kagkarlsson.scheduler.task.TaskInstanceId;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.schedule.api.DueItem;
import com.plant.eam.schedule.api.DueView;
import com.plant.eam.schedule.api.RecurrenceRuleSpec;
import com.plant.eam.schedule.api.RecurrenceRuleView;
import com.plant.eam.schedule.api.ScheduleApi;
import com.plant.eam.schedule.api.ScheduleDueDeferred;
import com.plant.eam.schedule.api.ScheduleDueDone;
import com.plant.eam.schedule.api.ScheduleDueGenerated;
import com.plant.eam.schedule.api.ScheduleDueSkipped;
import com.plant.eam.schedule.domain.ScheduleCycleCalculator;
import com.plant.eam.schedule.domain.ScheduleErrors;
import com.plant.eam.schedule.spi.DueHandler;
import com.plant.eam.schedule.spi.RuntimeProvider;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class ScheduleService implements ScheduleApi, com.plant.eam.schedule.api.GeneratedDueApi {
    @Override
    @Transactional
    public void reopen(UUID id, String type, UUID document) {
        var row = loadDue(id, true);
        if (!"GENERATED".equals(row.status())
                || !Objects.equals(row.generatedDocType(), type)
                || document == null
                || !document.equals(row.generatedDocId()))
            throw new BizException(ScheduleErrors.DUE_GENERATION_CONFLICT);
        jdbcTemplate.update(
                """
                update sys.sch_due set status='UPCOMING',generated_doc_type=null,generated_doc_id=null,
                    generated_at=null,updated_at=?,version=version+1 where id=?
                """,
                OffsetDateTime.now(clock),
                id);
    }

    @Override
    @Transactional(readOnly = true)
    public RecurrenceRuleView rule(UUID id) {
        return loadRule(id, false).view(objectMapper);
    }

    private static final List<String> TRIGGER_KINDS = List.of("TIME", "RUNTIME", "TIME_OR_RUNTIME");
    private static final List<String> CYCLE_MODES = List.of("FLOATING", "FIXED");
    private static final List<String> INTERVAL_UNITS = List.of("DAY", "WEEK", "MONTH", "YEAR");
    private static final List<String> ACTIVE_DUE_STATUSES =
            List.of("UPCOMING", "GENERATED", "DEFERRED");
    private static final int MAX_OWNER_TYPE_LENGTH = 40;
    private static final int MAX_OBJECT_TYPE_LENGTH = 20;
    private static final int MAX_DOCUMENT_TYPE_LENGTH = 40;
    private static final int MAX_PAUSE_REASON_LENGTH = 200;
    private static final int MAX_ACTION_REASON_LENGTH = 300;
    private static final int MAX_CALENDAR_MONTH = 12;
    private static final int MAX_DECIMAL_PRECISION = 12;

    private static final RowMapper<RuleRow> RULE_ROW_MAPPER =
            (rs, rowNum) ->
                    new RuleRow(
                            rs.getObject("id", UUID.class),
                            rs.getString("owner_type"),
                            rs.getObject("owner_id", UUID.class),
                            rs.getString("object_type"),
                            rs.getObject("object_id", UUID.class),
                            rs.getString("trigger_kind"),
                            rs.getString("cycle_mode"),
                            (Integer) rs.getObject("interval_value"),
                            rs.getString("interval_unit"),
                            rs.getString("calendar_spec"),
                            rs.getBigDecimal("runtime_interval_hours"),
                            rs.getBigDecimal("advance_runtime_hours"),
                            rs.getInt("advance_days"),
                            rs.getObject("anchor_date", LocalDate.class),
                            rs.getObject("last_planned_date", LocalDate.class),
                            rs.getObject("last_done_at", OffsetDateTime.class),
                            rs.getBigDecimal("last_done_runtime"),
                            rs.getObject("next_due_date", LocalDate.class),
                            rs.getBigDecimal("next_due_runtime"),
                            rs.getBoolean("paused"),
                            rs.getString("pause_reason"),
                            rs.getBoolean("enabled"),
                            rs.getInt("version"));

    private static final RowMapper<DueRow> DUE_ROW_MAPPER =
            (rs, rowNum) ->
                    new DueRow(
                            rs.getObject("id", UUID.class),
                            rs.getObject("rule_id", UUID.class),
                            rs.getString("status"),
                            rs.getString("owner_type"),
                            rs.getObject("owner_id", UUID.class),
                            rs.getString("object_type"),
                            rs.getObject("object_id", UUID.class),
                            rs.getObject("due_date", LocalDate.class),
                            rs.getBigDecimal("due_runtime"),
                            rs.getString("generated_doc_type"),
                            rs.getObject("generated_doc_id", UUID.class),
                            rs.getObject("generated_at", OffsetDateTime.class),
                            rs.getObject("done_at", OffsetDateTime.class),
                            (Boolean) rs.getObject("on_time"),
                            rs.getObject("deferred_to", LocalDate.class),
                            rs.getInt("defer_count"),
                            rs.getString("remark"));

    private final JdbcTemplate jdbcTemplate;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final AuditApi auditApi;
    private final ObjectProvider<SchedulerClient> schedulerClientProvider;
    private final ObjectProvider<ScheduleTaskCatalog> taskCatalogProvider;
    private final ScheduleParameterService parameters;
    private final ScheduleCycleCalculator cycleCalculator = new ScheduleCycleCalculator();
    private final List<DueHandler> dueHandlers;
    private final List<RuntimeProvider> runtimeProviders;

    public ScheduleService(
            JdbcTemplate jdbcTemplate,
            Ids ids,
            Clock clock,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher,
            AuditApi auditApi,
            ObjectProvider<SchedulerClient> schedulerClientProvider,
            ObjectProvider<ScheduleTaskCatalog> taskCatalogProvider,
            ScheduleParameterService parameters,
            List<DueHandler> dueHandlers,
            List<RuntimeProvider> runtimeProviders) {
        this.jdbcTemplate = jdbcTemplate;
        this.ids = ids;
        this.clock = clock;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
        this.auditApi = auditApi;
        this.schedulerClientProvider = schedulerClientProvider;
        this.taskCatalogProvider = taskCatalogProvider;
        this.parameters = parameters;
        this.dueHandlers = List.copyOf(dueHandlers);
        this.runtimeProviders = List.copyOf(runtimeProviders);
        uniqueByCode(this.dueHandlers, DueHandler::ownerType, "到期处理器重复");
        if (this.runtimeProviders.size() > 1) {
            throw new IllegalStateException("运行小时提供器只能登记一个");
        }
    }

    @Override
    @Transactional
    public UUID upsertRule(RecurrenceRuleSpec spec) {
        ValidatedSpec validated = validate(spec);
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID id = ids.newId();
        return jdbcTemplate.queryForObject(
                "insert into sys.sch_rule (id, owner_type, owner_id, object_type, object_id, trigger_kind, cycle_mode, interval_value, interval_unit, calendar_spec, runtime_interval_hours, advance_runtime_hours, advance_days, anchor_date, next_due_date, next_due_runtime, paused, pause_reason, enabled, created_at, updated_at, version) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0) on conflict (owner_type, owner_id) do update set object_type = excluded.object_type, object_id = excluded.object_id, trigger_kind = excluded.trigger_kind, cycle_mode = excluded.cycle_mode, interval_value = excluded.interval_value, interval_unit = excluded.interval_unit, calendar_spec = excluded.calendar_spec, runtime_interval_hours = excluded.runtime_interval_hours, advance_runtime_hours = excluded.advance_runtime_hours, advance_days = excluded.advance_days, anchor_date = excluded.anchor_date, next_due_date = excluded.next_due_date, next_due_runtime = excluded.next_due_runtime, paused = excluded.paused, pause_reason = excluded.pause_reason, enabled = excluded.enabled, updated_at = excluded.updated_at, version = sys.sch_rule.version + 1 returning id",
                UUID.class,
                id,
                validated.ownerType(),
                validated.ownerId(),
                validated.objectType(),
                validated.objectId(),
                validated.triggerKind(),
                validated.cycleMode(),
                validated.intervalValue(),
                validated.intervalUnit(),
                validated.calendarJson(),
                validated.runtimeIntervalHours(),
                validated.advanceRuntimeHours(),
                validated.advanceDays(),
                validated.anchorDate(),
                validated.nextDueDate(),
                validated.nextDueRuntime(),
                validated.paused(),
                validated.pauseReason(),
                validated.enabled(),
                now,
                now);
    }

    @Override
    @Transactional
    public boolean scheduleOnce(
            String jobCode, UUID instanceId, OffsetDateTime runAt, Map<String, String> data) {
        if (jobCode == null
                || instanceId == null
                || runAt == null
                || data == null
                || !taskCatalogProvider.getObject().isOneTime(jobCode)) {
            throw new BizException(ScheduleErrors.ONE_TIME_TASK_INVALID);
        }
        try {
            return schedulerClientProvider
                    .getObject()
                    .scheduleIfNotExists(
                            new TaskInstance<>(jobCode, instanceId.toString(), Map.copyOf(data)),
                            runAt.toInstant());
        } catch (RuntimeException exception) {
            throw new BizException(ScheduleErrors.ONE_TIME_TASK_INVALID);
        }
    }

    @Override
    @Transactional
    public void cancelOneTime(String jobCode, UUID instanceId) {
        if (jobCode == null
                || instanceId == null
                || !taskCatalogProvider.getObject().isOneTime(jobCode)) {
            throw new BizException(ScheduleErrors.ONE_TIME_TASK_INVALID);
        }
        try {
            schedulerClientProvider
                    .getObject()
                    .cancel(TaskInstanceId.of(jobCode, instanceId.toString()));
        } catch (
                com.github.kagkarlsson.scheduler.exceptions.TaskInstanceNotFoundException
                        exception) {
            // 规格：P4 5.1/Q-173；取消操作幂等，业务完成时任务可能未创建或已执行。
        }
    }

    @Override
    @Transactional
    public void pause(UUID ruleId, String reason) {
        if (isBlank(reason) || reason.trim().length() > MAX_PAUSE_REASON_LENGTH) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
        RuleRow rule = loadRule(ruleId, true);
        jdbcTemplate.update(
                "update sys.sch_rule set paused = true, pause_reason = ?, updated_at = ?, version = version + 1 where id = ?",
                reason.trim(),
                OffsetDateTime.now(clock),
                rule.id());
    }

    @Override
    @Transactional
    public void resume(UUID ruleId) {
        RuleRow rule = loadRule(ruleId, true);
        jdbcTemplate.update(
                "update sys.sch_rule set paused = false, pause_reason = null, updated_at = ?, version = version + 1 where id = ?",
                OffsetDateTime.now(clock),
                rule.id());
    }

    @Override
    @Transactional
    public void markGenerated(UUID dueId, String generatedDocType, UUID generatedDocId) {
        if (generatedDocType == null
                || generatedDocType.isBlank()
                || generatedDocType.length() > MAX_DOCUMENT_TYPE_LENGTH
                || generatedDocId == null) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
        DueRow due = loadDue(dueId, true);
        if (due.generatedDocId() != null) {
            if (due.generatedDocId().equals(generatedDocId)
                    && due.generatedDocType().equals(generatedDocType)) {
                return;
            }
            throw new BizException(ScheduleErrors.DUE_GENERATION_CONFLICT);
        }
        if (!List.of("UPCOMING", "DEFERRED").contains(due.status())) {
            throw new BizException(ScheduleErrors.DUE_STATE_CONFLICT);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "update sys.sch_due set status = 'GENERATED', generated_doc_type = ?, generated_doc_id = ?, generated_at = ?, updated_at = ?, version = version + 1 where id = ?",
                generatedDocType,
                generatedDocId,
                now,
                now,
                due.id());
    }

    @Override
    @Transactional
    public void markDone(UUID dueId, OffsetDateTime doneAt, BigDecimal runtimeHoursOrNull) {
        if (doneAt == null || runtimeHoursOrNull != null && !validDecimal(runtimeHoursOrNull)) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
        DueRow due = loadDue(dueId, true);
        RuleRow rule = loadRule(due.ruleId(), true);
        if ("DONE".equals(due.status())) {
            if (due.doneAt() != null && due.doneAt().toInstant().equals(doneAt.toInstant())) {
                return;
            }
            throw new BizException(ScheduleErrors.DUE_STATE_CONFLICT);
        }
        if (!"GENERATED".equals(due.status())) {
            throw new BizException(ScheduleErrors.DUE_STATE_CONFLICT);
        }
        Boolean onTime = isOnTime(rule, due, doneAt, runtimeHoursOrNull);
        boolean floating = "FLOATING".equals(rule.cycleMode());
        LocalDate base = floating ? doneAt.toLocalDate() : due.dueDate();
        BigDecimal meter =
                floating && runtimeHoursOrNull != null ? runtimeHoursOrNull : due.dueRuntime();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "update sys.sch_due set status = 'DONE', done_at = ?, on_time = ?, updated_at = ?, version = version + 1 where id = ?",
                doneAt,
                onTime,
                now,
                due.id());
        LocalDate nextDate =
                hasTimeTrigger(rule.triggerKind())
                        ? cycleCalculator.nextDate(rule.view(objectMapper), base)
                        : null;
        BigDecimal nextRuntime =
                hasRuntimeTrigger(rule.triggerKind())
                        ? meter.add(rule.runtimeIntervalHours())
                        : null;
        updateRuleAfterCycle(rule, due, doneAt, runtimeHoursOrNull, nextDate, nextRuntime);
        eventPublisher.publishEvent(
                new ScheduleDueDone(due.id(), rule.ownerType(), rule.ownerId(), doneAt, onTime));
    }

    @Override
    @Transactional
    public void defer(UUID dueId, LocalDate newDate, String reason) {
        if (newDate == null) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
        requireReason(reason);
        DueRow due = loadDue(dueId, true);
        if (!ACTIVE_DUE_STATUSES.contains(due.status())) {
            throw new BizException(ScheduleErrors.DUE_STATE_CONFLICT);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "update sys.sch_due set status = 'DEFERRED', deferred_to = ?, defer_count = defer_count + 1, remark = ?, updated_at = ?, version = version + 1 where id = ?",
                newDate,
                reason.trim(),
                now,
                due.id());
        eventPublisher.publishEvent(
                new ScheduleDueDeferred(due.id(), due.ownerType(), due.ownerId(), newDate, now));
    }

    @Override
    @Transactional
    public void skip(UUID dueId, String reason) {
        requireReason(reason);
        DueRow due = loadDue(dueId, true);
        RuleRow rule = loadRule(due.ruleId(), true);
        if (!List.of("UPCOMING", "DEFERRED").contains(due.status())) {
            throw new BizException(ScheduleErrors.DUE_STATE_CONFLICT);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "update sys.sch_due set status = 'SKIPPED', remark = ?, updated_at = ?, version = version + 1 where id = ?",
                reason.trim(),
                now,
                due.id());
        LocalDate nextDate =
                hasTimeTrigger(rule.triggerKind())
                        ? cycleCalculator.nextDate(rule.view(objectMapper), due.dueDate())
                        : null;
        BigDecimal nextRuntime =
                hasRuntimeTrigger(rule.triggerKind())
                        ? due.dueRuntime().add(rule.runtimeIntervalHours())
                        : null;
        updateRuleAfterCycle(rule, due, null, null, nextDate, nextRuntime);
        eventPublisher.publishEvent(
                new ScheduleDueSkipped(
                        due.id(), rule.ownerType(), rule.ownerId(), reason.trim(), now));
    }

    @Override
    @Transactional
    public void setNextDue(UUID ruleId, LocalDate nextDueDate, String reason) {
        if (nextDueDate == null) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
        requireReason(reason);
        RuleRow rule = loadRule(ruleId, true);
        if (!hasTimeTrigger(rule.triggerKind())) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
        jdbcTemplate.update(
                "update sys.sch_rule set next_due_date = ?, updated_at = ?, version = version + 1 where id = ?",
                nextDueDate,
                OffsetDateTime.now(clock),
                rule.id());
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        "SCHEDULE_SET_NEXT_DUE",
                        "schedule",
                        "SCHEDULE_RULE",
                        rule.id(),
                        null,
                        null,
                        "周期规则下次到期日已调整",
                        new NextDueAuditDetail(rule.nextDueDate(), nextDueDate, reason.trim())));
    }

    @Override
    @Transactional(readOnly = true)
    public List<DueView> upcoming(String ownerType, LocalDate until) {
        if (ownerType == null || ownerType.isBlank() || until == null) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
        return jdbcTemplate.query(
                "select d.id, d.rule_id, r.owner_type, r.owner_id, d.due_date, d.due_runtime, d.status, d.generated_doc_type, d.generated_doc_id, d.generated_at, d.done_at, d.on_time, d.deferred_to, d.defer_count, d.remark from sys.sch_due d join sys.sch_rule r on r.id = d.rule_id where r.owner_type = ? and (d.due_date is null or d.due_date <= ?) and d.status in ('UPCOMING', 'GENERATED', 'DEFERRED') order by d.due_date nulls last, d.due_runtime nulls last, d.id",
                (rs, rowNum) ->
                        new DueView(
                                rs.getObject("id", UUID.class),
                                rs.getObject("rule_id", UUID.class),
                                rs.getString("owner_type"),
                                rs.getObject("owner_id", UUID.class),
                                rs.getObject("due_date", LocalDate.class),
                                rs.getBigDecimal("due_runtime"),
                                rs.getString("status"),
                                rs.getString("generated_doc_type"),
                                rs.getObject("generated_doc_id", UUID.class),
                                rs.getObject("generated_at", OffsetDateTime.class),
                                rs.getObject("done_at", OffsetDateTime.class),
                                (Boolean) rs.getObject("on_time"),
                                rs.getObject("deferred_to", LocalDate.class),
                                rs.getInt("defer_count"),
                                rs.getString("remark")),
                ownerType,
                until);
    }

    @Transactional
    public int scanDue() {
        List<RuleRow> rules =
                jdbcTemplate.query(
                        "select * from sys.sch_rule where enabled = true and paused = false order by owner_type, owner_id for update",
                        RULE_ROW_MAPPER);
        Map<String, DueHandler> handlers =
                uniqueByCode(dueHandlers, DueHandler::ownerType, "到期处理器重复");
        Map<String, List<DueItem>> dueByOwner = new HashMap<>();
        LocalDate today = LocalDate.now(clock);
        OffsetDateTime now = OffsetDateTime.now(clock);
        int generated = 0;
        for (RuleRow rule : rules) {
            if (hasOpenDue(rule.id()) || !isDue(rule, today, now)) {
                continue;
            }
            UUID dueId = ids.newId();
            jdbcTemplate.update(
                    "insert into sys.sch_due (id, rule_id, due_date, due_runtime, status, created_at, updated_at, version) values (?, ?, ?, ?, 'UPCOMING', ?, ?, 0)",
                    dueId,
                    rule.id(),
                    rule.nextDueDate(),
                    rule.nextDueRuntime(),
                    now,
                    now);
            DueItem item =
                    new DueItem(
                            dueId,
                            rule.id(),
                            rule.ownerType(),
                            rule.ownerId(),
                            rule.objectType(),
                            rule.objectId(),
                            rule.nextDueDate(),
                            rule.nextDueRuntime(),
                            0,
                            null);
            dueByOwner.computeIfAbsent(rule.ownerType(), ignored -> new ArrayList<>()).add(item);
            eventPublisher.publishEvent(
                    new ScheduleDueGenerated(dueId, rule.ownerType(), rule.ownerId(), now));
            generated++;
        }
        for (Map.Entry<String, List<DueItem>> entry : dueByOwner.entrySet()) {
            DueHandler handler = handlers.get(entry.getKey());
            if (handler == null) {
                throw new BizException(ScheduleErrors.DUE_HANDLER_UNAVAILABLE);
            }
            handler.onDue(List.copyOf(entry.getValue()));
        }
        return generated;
    }

    private boolean isDue(RuleRow rule, LocalDate today, OffsetDateTime now) {
        boolean timeDue = false;
        if (hasTimeTrigger(rule.triggerKind())) {
            timeDue = !rule.nextDueDate().minusDays(rule.advanceDays()).isAfter(today);
        }
        // V01 任一先到。日期已满足时，暂缺读数不能吞掉当次到期，关单再核实际小时。
        if (timeDue && "TIME_OR_RUNTIME".equals(rule.triggerKind())) {
            return true;
        }
        boolean runtimeDue = false;
        if (hasRuntimeTrigger(rule.triggerKind())) {
            RuntimeProvider provider = runtimeProviders.stream().findFirst().orElse(null);
            if (provider == null
                    || rule.objectId() == null
                    || !"EQUIPMENT".equals(rule.objectType())) {
                throw new BizException(ScheduleErrors.RUNTIME_PROVIDER_UNAVAILABLE);
            }
            BigDecimal cumulative = provider.cumulativeHours(rule.objectId(), now);
            if (cumulative == null) {
                throw new BizException(ScheduleErrors.RUNTIME_PROVIDER_UNAVAILABLE);
            }
            BigDecimal threshold = rule.nextDueRuntime().subtract(rule.advanceRuntimeHours());
            runtimeDue = cumulative.compareTo(threshold) >= 0;
        }
        return switch (rule.triggerKind()) {
            case "TIME" -> timeDue;
            case "RUNTIME" -> runtimeDue;
            case "TIME_OR_RUNTIME" -> timeDue || runtimeDue;
            default -> throw new BizException(ScheduleErrors.RULE_INVALID);
        };
    }

    private boolean hasOpenDue(UUID ruleId) {
        Boolean exists =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.sch_due where rule_id = ? and status in ('UPCOMING', 'GENERATED', 'DEFERRED'))",
                        Boolean.class,
                        ruleId);
        return Boolean.TRUE.equals(exists);
    }

    private RuleRow loadRule(UUID ruleId, boolean lock) {
        if (ruleId == null) {
            throw new BizException(ScheduleErrors.RULE_NOT_FOUND);
        }
        String sql =
                lock
                        ? "select * from sys.sch_rule where id = ? for update"
                        : "select * from sys.sch_rule where id = ?";
        List<RuleRow> rows = jdbcTemplate.query(sql, RULE_ROW_MAPPER, ruleId);
        if (rows.isEmpty()) {
            throw new BizException(ScheduleErrors.RULE_NOT_FOUND);
        }
        return rows.getFirst();
    }

    private DueRow loadDue(UUID dueId, boolean lock) {
        if (dueId == null) {
            throw new BizException(ScheduleErrors.DUE_NOT_FOUND);
        }
        String sql =
                lock
                        ? "select d.*, r.owner_type, r.owner_id, r.object_type, r.object_id from sys.sch_due d join sys.sch_rule r on r.id = d.rule_id where d.id = ? for update of d"
                        : "select d.*, r.owner_type, r.owner_id, r.object_type, r.object_id from sys.sch_due d join sys.sch_rule r on r.id = d.rule_id where d.id = ?";
        List<DueRow> rows = jdbcTemplate.query(sql, DUE_ROW_MAPPER, dueId);
        if (rows.isEmpty()) {
            throw new BizException(ScheduleErrors.DUE_NOT_FOUND);
        }
        return rows.getFirst();
    }

    private void updateRuleAfterCycle(
            RuleRow rule,
            DueRow due,
            OffsetDateTime doneAt,
            BigDecimal doneRuntime,
            LocalDate nextDate,
            BigDecimal nextRuntime) {
        jdbcTemplate.update(
                "update sys.sch_rule set last_planned_date = ?, last_done_at = coalesce(?, last_done_at), last_done_runtime = coalesce(?, last_done_runtime), next_due_date = ?, next_due_runtime = ?, updated_at = ?, version = version + 1 where id = ?",
                due.dueDate(),
                doneAt,
                doneRuntime,
                nextDate,
                nextRuntime,
                OffsetDateTime.now(clock),
                rule.id());
    }

    private Boolean isOnTime(
            RuleRow rule, DueRow due, OffsetDateTime doneAt, BigDecimal doneRuntime) {
        boolean onTime = true;
        if (hasTimeTrigger(rule.triggerKind()) && doneAt.toLocalDate().isAfter(due.dueDate())) {
            onTime = false;
        }
        if (hasRuntimeTrigger(rule.triggerKind())) {
            if (doneRuntime == null) {
                return null;
            }
            if (doneRuntime.compareTo(due.dueRuntime()) > 0) {
                onTime = false;
            }
        }
        return onTime;
    }

    private ValidatedSpec validate(RecurrenceRuleSpec spec) {
        if (spec == null
                || isBlank(spec.ownerType())
                || spec.ownerType().length() > MAX_OWNER_TYPE_LENGTH
                || spec.ownerId() == null
                || !TRIGGER_KINDS.contains(spec.triggerKind())
                || !CYCLE_MODES.contains(spec.cycleMode())
                || spec.objectType() != null && spec.objectType().length() > MAX_OBJECT_TYPE_LENGTH
                || isBlank(spec.pauseReason()) && spec.paused()
                || spec.pauseReason() != null
                        && spec.pauseReason().length() > MAX_PAUSE_REASON_LENGTH
                || spec.advanceDays() != null && spec.advanceDays() < 0) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
        boolean usesTime = hasTimeTrigger(spec.triggerKind());
        boolean usesRuntime = hasRuntimeTrigger(spec.triggerKind());
        JsonNode calendar = spec.calendarSpec();
        boolean hasCalendar = calendar != null && !calendar.isNull();
        LocalDate anchorDate = spec.anchorDate();
        LocalDate nextDate = spec.nextDueDate();
        Integer intervalValue = spec.intervalValue();
        String intervalUnit = spec.intervalUnit();
        BigDecimal runtimeInterval = spec.runtimeIntervalHours();
        BigDecimal nextRuntime = spec.nextDueRuntime();
        BigDecimal advanceRuntime =
                spec.advanceRuntimeHours() == null ? BigDecimal.ZERO : spec.advanceRuntimeHours();
        int advanceDays = 0;

        if (usesTime) {
            advanceDays = parameters.generateAheadDays();
            if (hasCalendar) {
                validateCalendar(calendar);
                if (!"FIXED".equals(spec.cycleMode())) {
                    throw new BizException(ScheduleErrors.RULE_INVALID);
                }
                if (anchorDate == null) {
                    throw new BizException(ScheduleErrors.RULE_INVALID);
                }
                if (nextDate != null && !nextDate.equals(anchorDate)) {
                    throw new BizException(ScheduleErrors.RULE_INVALID);
                }
                nextDate = anchorDate;
                if (intervalValue != null || intervalUnit != null) {
                    throw new BizException(ScheduleErrors.RULE_INVALID);
                }
            } else if (intervalValue == null
                    || intervalValue <= 0
                    || !INTERVAL_UNITS.contains(intervalUnit)
                    || nextDate == null) {
                throw new BizException(ScheduleErrors.RULE_INVALID);
            }
            if ("FIXED".equals(spec.cycleMode()) && anchorDate == null) {
                anchorDate = nextDate;
            }
        } else if (nextDate != null
                || intervalValue != null
                || intervalUnit != null
                || hasCalendar) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }

        if (usesRuntime) {
            if (runtimeInterval == null
                    || !positiveDecimal(runtimeInterval)
                    || nextRuntime == null
                    || !validDecimal(nextRuntime)
                    || spec.objectId() == null
                    || !"EQUIPMENT".equals(spec.objectType())) {
                throw new BizException(ScheduleErrors.RULE_INVALID);
            }
        } else if (runtimeInterval != null || nextRuntime != null) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
        if (!validDecimal(advanceRuntime)) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
        return new ValidatedSpec(
                spec.ownerType().trim(),
                spec.ownerId(),
                spec.objectType(),
                spec.objectId(),
                spec.triggerKind(),
                spec.cycleMode(),
                intervalValue,
                intervalUnit,
                hasCalendar ? json(calendar) : null,
                runtimeInterval,
                advanceRuntime,
                advanceDays,
                anchorDate,
                nextDate,
                nextRuntime,
                spec.paused(),
                spec.pauseReason() == null ? null : spec.pauseReason().trim(),
                spec.enabled());
    }

    private void validateCalendar(JsonNode calendar) {
        if (!calendar.isObject()) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
        JsonNode months = calendar.get("months");
        if (months == null || !months.isArray() || months.isEmpty()) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
        for (JsonNode month : months) {
            if (!month.canConvertToInt()
                    || month.intValue() < 1
                    || month.intValue() > MAX_CALENDAR_MONTH) {
                throw new BizException(ScheduleErrors.RULE_INVALID);
            }
        }
    }

    private String json(JsonNode value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
    }

    private static boolean hasTimeTrigger(String triggerKind) {
        return "TIME".equals(triggerKind) || "TIME_OR_RUNTIME".equals(triggerKind);
    }

    private static boolean hasRuntimeTrigger(String triggerKind) {
        return "RUNTIME".equals(triggerKind) || "TIME_OR_RUNTIME".equals(triggerKind);
    }

    private static boolean validDecimal(BigDecimal value) {
        return value != null
                && value.signum() >= 0
                && value.stripTrailingZeros().scale() <= 1
                && value.precision() <= MAX_DECIMAL_PRECISION;
    }

    private static boolean positiveDecimal(BigDecimal value) {
        return validDecimal(value) && value.signum() > 0;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static void requireReason(String reason) {
        if (isBlank(reason) || reason.trim().length() > MAX_ACTION_REASON_LENGTH) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
    }

    private static <T> Map<String, T> uniqueByCode(
            List<T> values, Function<T, String> code, String errorPrefix) {
        return values.stream()
                .collect(
                        Collectors.toMap(
                                code,
                                Function.identity(),
                                (first, second) -> {
                                    throw new IllegalStateException(
                                            errorPrefix + "：" + code.apply(first));
                                }));
    }

    private record ValidatedSpec(
            String ownerType,
            UUID ownerId,
            String objectType,
            UUID objectId,
            String triggerKind,
            String cycleMode,
            Integer intervalValue,
            String intervalUnit,
            String calendarJson,
            BigDecimal runtimeIntervalHours,
            BigDecimal advanceRuntimeHours,
            int advanceDays,
            LocalDate anchorDate,
            LocalDate nextDueDate,
            BigDecimal nextDueRuntime,
            boolean paused,
            String pauseReason,
            boolean enabled) {}

    private record RuleRow(
            UUID id,
            String ownerType,
            UUID ownerId,
            String objectType,
            UUID objectId,
            String triggerKind,
            String cycleMode,
            Integer intervalValue,
            String intervalUnit,
            String calendarJson,
            BigDecimal runtimeIntervalHours,
            BigDecimal advanceRuntimeHours,
            int advanceDays,
            LocalDate anchorDate,
            LocalDate lastPlannedDate,
            OffsetDateTime lastDoneAt,
            BigDecimal lastDoneRuntime,
            LocalDate nextDueDate,
            BigDecimal nextDueRuntime,
            boolean paused,
            String pauseReason,
            boolean enabled,
            int version) {

        private RecurrenceRuleView view(ObjectMapper objectMapper) {
            JsonNode calendar = null;
            if (calendarJson != null) {
                try {
                    calendar = objectMapper.readTree(calendarJson);
                } catch (JacksonException exception) {
                    throw new BizException(ScheduleErrors.RULE_CALCULATION_FAILED);
                }
            }
            return new RecurrenceRuleView(
                    id,
                    ownerType,
                    ownerId,
                    objectType,
                    objectId,
                    triggerKind,
                    cycleMode,
                    intervalValue,
                    intervalUnit,
                    calendar,
                    runtimeIntervalHours,
                    advanceRuntimeHours,
                    advanceDays,
                    anchorDate,
                    lastPlannedDate,
                    lastDoneAt,
                    lastDoneRuntime,
                    nextDueDate,
                    nextDueRuntime,
                    paused,
                    pauseReason,
                    enabled,
                    version);
        }
    }

    private record DueRow(
            UUID id,
            UUID ruleId,
            String status,
            String ownerType,
            UUID ownerId,
            String objectType,
            UUID objectId,
            LocalDate dueDate,
            BigDecimal dueRuntime,
            String generatedDocType,
            UUID generatedDocId,
            OffsetDateTime generatedAt,
            OffsetDateTime doneAt,
            Boolean onTime,
            LocalDate deferredTo,
            int deferCount,
            String remark) {}

    private record NextDueAuditDetail(
            LocalDate previousDueDate, LocalDate nextDueDate, String reason) {}
}

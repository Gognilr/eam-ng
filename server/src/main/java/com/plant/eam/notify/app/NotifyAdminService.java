package com.plant.eam.notify.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleNotifyEventDef;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.notify.api.NotifyAdminApi;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyEventCommand;
import com.plant.eam.notify.api.NotifyRuleCommand;
import com.plant.eam.notify.api.NotifyRuleView;
import com.plant.eam.notify.api.NotifyStats;
import com.plant.eam.notify.api.NotifyTemplateCommand;
import com.plant.eam.notify.api.NotifyTemplateView;
import com.plant.eam.notify.domain.NotifyErrors;
import com.plant.eam.rule.api.ConditionEvaluator;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
class NotifyAdminService implements NotifyAdminApi {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Ids ids;
    private final Clock clock;
    private final CurrentUserApi currentUser;
    private final AuditApi audit;
    private final NotifyEventCatalog events;
    private final ConditionEvaluator conditions;
    private final NotifyTemplateValidator templates;
    private final NotifyTemplateRenderer renderer;
    private final NotifyApi notify;

    NotifyAdminService(
            JdbcTemplate jdbc,
            ObjectMapper mapper,
            Ids ids,
            Clock clock,
            CurrentUserApi currentUser,
            AuditApi audit,
            NotifyEventCatalog events,
            ConditionEvaluator conditions,
            NotifyTemplateValidator templates,
            NotifyTemplateRenderer renderer,
            NotifyApi notify) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.ids = ids;
        this.clock = clock;
        this.currentUser = currentUser;
        this.audit = audit;
        this.events = events;
        this.conditions = conditions;
        this.templates = templates;
        this.renderer = renderer;
        this.notify = notify;
    }

    @Override
    public List<ModuleNotifyEventDef> events() {
        return events.events();
    }

    @Override
    @Transactional(readOnly = true)
    public List<NotifyRuleView> rules() {
        return jdbc.query(
                "select * from sys.ntf_rule order by event_code, name, id",
                (rs, row) -> ruleView(rs));
    }

    @Override
    @Transactional(readOnly = true)
    public List<NotifyTemplateView> templates() {
        return jdbc.query(
                "select id, code, title_tpl, body_tpl, masked_tpl from sys.ntf_template order by code",
                (rs, row) ->
                        new NotifyTemplateView(
                                rs.getObject("id", UUID.class),
                                rs.getString("code"),
                                rs.getString("title_tpl"),
                                rs.getString("body_tpl"),
                                rs.getString("masked_tpl")));
    }

    @Override
    @Transactional
    public NotifyTemplateView saveTemplate(NotifyTemplateCommand command) {
        if (command == null
                || blank(command.code())
                || command.code().length() > 64 // hardcode-ok: 匹配 P4 1.5 的模板编码列长度。
                || command.titleTemplate() == null
                || command.titleTemplate().length() > 200 // hardcode-ok: 匹配 P4 1.5 的模板标题列长度。
                || command.bodyTemplate() == null
                || command.maskedTemplate() != null
                        && command.maskedTemplate().length()
                                > 300) { // hardcode-ok: 匹配 P4 1.5 的脱敏模板列长度。
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID operatorId = currentUser.current().id();
        UUID existing =
                jdbc.query(
                        "select id from sys.ntf_template where code = ?",
                        rs -> rs.next() ? rs.getObject(1, UUID.class) : null,
                        command.code());
        UUID id = existing == null ? ids.newId() : existing;
        if (existing == null) {
            jdbc.update(
                    "insert into sys.ntf_template (id, created_at, created_by, updated_at, updated_by, version, code, title_tpl, body_tpl, masked_tpl) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?)",
                    id,
                    now,
                    operatorId,
                    now,
                    operatorId,
                    command.code(),
                    command.titleTemplate(),
                    command.bodyTemplate(),
                    command.maskedTemplate());
        } else {
            jdbc.update(
                    "update sys.ntf_template set title_tpl = ?, body_tpl = ?, masked_tpl = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ?",
                    command.titleTemplate(),
                    command.bodyTemplate(),
                    command.maskedTemplate(),
                    now,
                    operatorId,
                    id);
        }
        audit.log(
                new AuditCommand(
                        "CONFIG",
                        "notify.template.save",
                        "notify",
                        null,
                        id,
                        operatorId,
                        null,
                        "保存通知模板",
                        java.util.Map.of("code", command.code())));
        return new NotifyTemplateView(
                id,
                command.code(),
                command.titleTemplate(),
                command.bodyTemplate(),
                command.maskedTemplate());
    }

    @Override
    @Transactional
    public UUID saveRule(NotifyRuleCommand command) {
        validateRule(command);
        ModuleNotifyEventDef event = events.require(command.eventCode());
        NotifyTemplateView template =
                jdbc
                        .query(
                                "select id, code, title_tpl, body_tpl, masked_tpl from sys.ntf_template where code = ?",
                                (rs, row) ->
                                        new NotifyTemplateView(
                                                rs.getObject("id", UUID.class),
                                                rs.getString("code"),
                                                rs.getString("title_tpl"),
                                                rs.getString("body_tpl"),
                                                rs.getString("masked_tpl")),
                                command.templateCode())
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(NotifyErrors.INVALID_CONFIGURATION));
        templates.validate(
                template.titleTemplate(),
                template.bodyTemplate(),
                template.maskedTemplate(),
                event);
        if (command.channels().contains("DINGTALK") && blank(template.maskedTemplate())) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        if (command.condition() != null && !command.condition().isNull()) {
            conditions.validate(command.condition(), events.facts(command.eventCode()));
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID operatorId = currentUser.current().id();
        UUID id = command.id() == null ? ids.newId() : command.id();
        String condition = json(command.condition());
        String recipients = json(command.recipients());
        String escalation = json(command.escalation());
        if (command.id() == null) {
            jdbc.update(
                    connection -> {
                        PreparedStatement ps =
                                connection.prepareStatement(
                                        "insert into sys.ntf_rule (id, created_at, created_by, updated_at, updated_by, version, event_code, name, condition, recipients, channels, advance_days, frequency, repeat_minutes, escalation, ack_required, respect_quiet, template_code, merge_key_expr, enabled) values (?, ?, ?, ?, ?, 0, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?)");
                        bindRule(
                                ps,
                                connection,
                                id,
                                now,
                                operatorId,
                                command,
                                condition,
                                recipients,
                                escalation);
                        return ps;
                    });
        } else {
            int updated =
                    jdbc.update(
                            connection -> {
                                PreparedStatement ps =
                                        connection.prepareStatement(
                                                "update sys.ntf_rule set updated_at = ?, updated_by = ?, version = version + 1, event_code = ?, name = ?, condition = ?::jsonb, recipients = ?::jsonb, channels = ?, advance_days = ?, frequency = ?, repeat_minutes = ?, escalation = ?::jsonb, ack_required = ?, respect_quiet = ?, template_code = ?, merge_key_expr = ?, enabled = ? where id = ?");
                                ps.setObject(1, now);
                                ps.setObject(2, operatorId);
                                ps.setString(3, command.eventCode());
                                ps.setString(4, command.name());
                                ps.setString(5, condition);
                                ps.setString(6, recipients);
                                ps.setArray(
                                        7,
                                        connection.createArrayOf(
                                                "varchar", command.channels().toArray()));
                                ps.setArray(8, intArray(connection, command.advanceDays()));
                                ps.setString(9, command.frequency());
                                ps.setObject(10, command.repeatMinutes());
                                ps.setString(11, escalation);
                                ps.setBoolean(12, command.ackRequired());
                                ps.setBoolean(13, command.respectQuiet());
                                ps.setString(14, command.templateCode());
                                ps.setString(15, command.mergeKeyExpr());
                                ps.setBoolean(16, command.enabled());
                                ps.setObject(17, id);
                                return ps;
                            });
            if (updated == 0) throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        audit.log(
                new AuditCommand(
                        "CONFIG",
                        "notify.rule.save",
                        "notify",
                        null,
                        id,
                        operatorId,
                        null,
                        "保存通知规则",
                        java.util.Map.of(
                                "eventCode", command.eventCode(), "enabled", command.enabled())));
        return id;
    }

    @Override
    @Transactional
    public void testRule(UUID ruleId, Map<String, Object> variables) {
        TestRuleRow rule =
                jdbc
                        .query(
                                "select event_code, template_code from sys.ntf_rule where id = ?",
                                (rs, row) ->
                                        new TestRuleRow(
                                                rs.getString("event_code"),
                                                rs.getString("template_code")),
                                ruleId)
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(NotifyErrors.MESSAGE_NOT_FOUND));
        ModuleNotifyEventDef event = events.require(rule.eventCode());
        Map<String, Object> supplied = variables == null ? Map.of() : variables;
        Map<String, Object> normalized =
                events.validateAndNormalize(
                        new NotifyEventCommand(
                                ids.newId(), rule.eventCode(), supplied, null, null));
        NotifyTemplateView template =
                jdbc
                        .query(
                                "select id, code, title_tpl, body_tpl, masked_tpl from sys.ntf_template where code = ?",
                                (rs, row) ->
                                        new NotifyTemplateView(
                                                rs.getObject("id", UUID.class),
                                                rs.getString("code"),
                                                rs.getString("title_tpl"),
                                                rs.getString("body_tpl"),
                                                rs.getString("masked_tpl")),
                                rule.templateCode())
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(NotifyErrors.INVALID_CONFIGURATION));
        templates.validate(
                template.titleTemplate(),
                template.bodyTemplate(),
                template.maskedTemplate(),
                event);
        String title = renderer.render(template.titleTemplate(), normalized);
        String body = renderer.render(template.bodyTemplate(), normalized);
        UUID operatorId = currentUser.current().id();
        notify.publishTest(ruleId, operatorId, rule.eventCode(), title, body);
        audit.log(
                new AuditCommand(
                        "CONFIG",
                        "notify.rule.test",
                        "notify",
                        null,
                        ruleId,
                        operatorId,
                        null,
                        "试发通知规则",
                        Map.of("eventCode", rule.eventCode())));
    }

    @Override
    @Transactional(readOnly = true)
    public NotifyStats stats() {
        long pending =
                count(
                        "select count(*) from sys.ntf_delivery where status in ('PENDING','DEFERRED')");
        long sent = count("select count(*) from sys.ntf_delivery where status = 'SENT'");
        long failed = count("select count(*) from sys.ntf_delivery where status = 'FAILED'");
        long acknowledged =
                count("select count(*) from sys.ntf_message where acked_at is not null");
        return new NotifyStats(pending, sent, failed, acknowledged);
    }

    private void validateRule(NotifyRuleCommand command) {
        if (command == null
                || blank(command.name())
                || command.name().length() > 100 // hardcode-ok: 匹配 P4 1.5 的通知规则名称列长度。
                || blank(command.eventCode())
                || command.recipients() == null
                || !command.recipients().isArray()
                || command.channels().isEmpty()
                || command.channels().stream()
                        .anyMatch(
                                channel -> !List.of("BROWSER", "APP", "DINGTALK").contains(channel))
                || !List.of("ONCE", "DAILY_DIGEST", "REPEAT").contains(command.frequency())
                || command.mergeKeyExpr() != null
                        && command.mergeKeyExpr().length()
                                > 100) { // hardcode-ok: 匹配 P4 1.5 的合并键列长度。
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        ModuleNotifyEventDef event = events.require(command.eventCode());
        if (command.advanceDays() != null
                && (!event.dueEvent()
                        || command.advanceDays().stream()
                                .anyMatch(day -> day == null || day < 0))) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        if ("REPEAT".equals(command.frequency())
                ? command.repeatMinutes() == null || command.repeatMinutes() <= 0
                : command.repeatMinutes() != null) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        if (event.category() == com.plant.eam.common.module.NotifyCategory.URGENT
                && !command.ackRequired()) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        validateStrategies(command.recipients());
        validateEscalation(command.escalation());
        if (command.mergeKeyExpr() != null) validateMergeKey(command.mergeKeyExpr(), event);
    }

    private void validateStrategies(JsonNode strategies) {
        for (JsonNode strategy : strategies) {
            if (!strategy.isObject() || !strategy.path("type").isTextual()) {
                throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
            }
            String type = strategy.path("type").asString();
            if (!List.of(
                            "TERRITORY_DUTY",
                            "SPECIALTY_ENGINEER",
                            "QUALIFICATION",
                            "ORG_LEVEL",
                            "ORG_DUTY",
                            "SUPERVISOR",
                            "FIELD",
                            "USERS",
                            "PARTICIPANT",
                            "PERMISSION")
                    .contains(type)) {
                throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
            }
            if ("USERS".equals(type)
                    && (!strategy.path("userIds").isArray()
                            || strategy.path("userIds").isEmpty())) {
                throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
            }
        }
    }

    private void validateEscalation(JsonNode escalation) {
        if (escalation == null || escalation.isNull()) return;
        if (!escalation.isArray()) throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        int previous = 0;
        for (JsonNode step : escalation) {
            int afterMinutes = step.path("afterMinutes").asInt(0);
            if (afterMinutes <= previous || !step.path("recipients").isArray()) {
                throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
            }
            validateStrategies(step.path("recipients"));
            previous = afterMinutes;
        }
    }

    private void validateMergeKey(String expression, ModuleNotifyEventDef event) {
        if (blank(expression)) throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        for (String part : expression.split("\\+", -1)) {
            String token = part.trim();
            if (!token.equals("event.code")
                    && !token.equals("week")
                    && event.variables().stream()
                            .noneMatch(variable -> variable.code().equals(token))) {
                throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
            }
        }
    }

    private void bindRule(
            PreparedStatement ps,
            Connection connection,
            UUID id,
            OffsetDateTime now,
            UUID operatorId,
            NotifyRuleCommand command,
            String condition,
            String recipients,
            String escalation)
            throws SQLException {
        ps.setObject(1, id);
        ps.setObject(2, now);
        ps.setObject(3, operatorId);
        ps.setObject(4, now);
        ps.setObject(5, operatorId);
        ps.setString(6, command.eventCode());
        ps.setString(7, command.name());
        ps.setString(8, condition);
        ps.setString(9, recipients);
        ps.setArray(10, connection.createArrayOf("varchar", command.channels().toArray()));
        ps.setArray(11, intArray(connection, command.advanceDays()));
        ps.setString(12, command.frequency());
        ps.setObject(13, command.repeatMinutes());
        ps.setString(14, escalation);
        ps.setBoolean(15, command.ackRequired());
        ps.setBoolean(16, command.respectQuiet());
        ps.setString(17, command.templateCode());
        ps.setString(18, command.mergeKeyExpr());
        ps.setBoolean(19, command.enabled());
    }

    private Array intArray(Connection connection, List<Integer> values) throws SQLException {
        return values == null ? null : connection.createArrayOf("integer", values.toArray());
    }

    private NotifyRuleView ruleView(ResultSet rs) throws SQLException {
        return new NotifyRuleView(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getString("event_code"),
                readJson(rs.getString("condition")),
                readJson(rs.getString("recipients")),
                strings(rs.getArray("channels")),
                integers(rs.getArray("advance_days")),
                rs.getString("frequency"),
                (Integer) rs.getObject("repeat_minutes"),
                readJson(rs.getString("escalation")),
                rs.getBoolean("ack_required"),
                rs.getBoolean("respect_quiet"),
                rs.getString("template_code"),
                rs.getString("merge_key_expr"),
                rs.getBoolean("enabled"),
                rs.getInt("version"));
    }

    private static List<String> strings(Array value) throws SQLException {
        if (value == null) return List.of();
        Object[] values = (Object[]) value.getArray();
        List<String> result = new ArrayList<>();
        for (Object item : values) result.add(item.toString());
        return List.copyOf(result);
    }

    private static List<Integer> integers(Array value) throws SQLException {
        if (value == null) return null;
        Object[] values = (Object[]) value.getArray();
        List<Integer> result = new ArrayList<>();
        for (Object item : values) result.add(((Number) item).intValue());
        return List.copyOf(result);
    }

    private JsonNode readJson(String value) {
        if (value == null) return null;
        try {
            return mapper.readTree(value);
        } catch (JacksonException exception) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
    }

    private long count(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0 : value;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private record TestRuleRow(String eventCode, String templateCode) {}
}

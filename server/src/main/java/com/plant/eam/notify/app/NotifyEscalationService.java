package com.plant.eam.notify.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyCommand;
import com.plant.eam.notify.domain.NotifyErrors;
import java.time.Clock;
import java.time.OffsetDateTime;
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
public class NotifyEscalationService {

    private final JdbcTemplate jdbc;
    private final NotifyApi notify;
    private final NotifyRecipientResolver recipients;
    private final UserQueryApi users;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final AuditApi audit;

    NotifyEscalationService(
            JdbcTemplate jdbc,
            NotifyApi notify,
            NotifyRecipientResolver recipients,
            UserQueryApi users,
            ObjectMapper mapper,
            Clock clock,
            AuditApi audit) {
        this.jdbc = jdbc;
        this.notify = notify;
        this.recipients = recipients;
        this.users = users;
        this.mapper = mapper;
        this.clock = clock;
        this.audit = audit;
    }

    @Transactional
    public void process(Map<String, String> taskData) {
        if (taskData == null
                || !taskData.containsKey("messageId")
                || !taskData.containsKey("level")) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        UUID messageId = parseUuid(taskData.get("messageId"));
        int level;
        try {
            level = Integer.parseInt(taskData.get("level"));
        } catch (NumberFormatException exception) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        process(messageId, level, taskData.get("recipientIds"));
    }

    /**
     * Exposed for scenario tests and operations replay; scheduled execution supplies resolved
     * recipients.
     */
    @Transactional
    public void process(UUID messageId, int level) {
        process(messageId, level, null);
    }

    private void process(UUID messageId, int level, String encodedRecipientIds) {
        if (messageId == null || level < 0)
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        List<MessageRow> rows =
                jdbc.query(
                        "select m.recipient_id, m.event_code, m.category, m.title, m.body, m.doc_type, m.doc_id, m.acked_at, m.handled_at, m.rule_id, r.escalation from sys.ntf_message m join sys.ntf_rule r on r.id = m.rule_id where m.id = ? for update of m",
                        (rs, row) ->
                                new MessageRow(
                                        rs.getObject("recipient_id", UUID.class),
                                        rs.getString("event_code"),
                                        rs.getString("category"),
                                        rs.getString("title"),
                                        rs.getString("body"),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class),
                                        rs.getObject("acked_at", OffsetDateTime.class),
                                        rs.getObject("handled_at", OffsetDateTime.class),
                                        rs.getObject("rule_id", UUID.class),
                                        rs.getString("escalation")),
                        messageId);
        if (rows.isEmpty()) return;
        MessageRow message = rows.getFirst();
        if (message.ackedAt() != null || message.handledAt() != null) return;
        JsonNode escalation = readJson(message.escalation());
        if (escalation == null || !escalation.isArray() || level >= escalation.size()) return;

        List<UUID> targetIds =
                encodedRecipientIds == null
                        ? resolveRecipients(escalation.get(level), message)
                        : parseRecipientIds(encodedRecipientIds);
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.update(
                "update sys.ntf_message set escalation_level = greatest(escalation_level, ?), updated_at = ?, version = version + 1 where id = ? and acked_at is null and handled_at is null",
                level + 1,
                now,
                messageId);
        for (UUID recipientId : targetIds) {
            UserRef recipient = users.user(recipientId).filter(UserRef::active).orElse(null);
            if (recipient == null) continue;
            notify.publish(
                    new NotifyCommand(
                            recipientId,
                            message.eventCode(),
                            message.category(),
                            message.title(),
                            message.body(),
                            message.docType(),
                            message.docId()));
        }
        audit.log(
                new AuditCommand(
                        "SYSTEM",
                        "notify.escalate",
                        "notify",
                        message.docType(),
                        message.docId(),
                        null,
                        null,
                        "通知升级任务执行",
                        Map.of(
                                "messageId",
                                messageId,
                                "level",
                                level + 1,
                                "recipientCount",
                                targetIds.size())));
    }

    private List<UUID> resolveRecipients(JsonNode step, MessageRow message) {
        return recipients
                .resolve(step.path("recipients"), Map.of(), message.docType(), message.docId())
                .stream()
                .filter(UserRef::active)
                .map(UserRef::id)
                .distinct()
                .toList();
    }

    private List<UUID> parseRecipientIds(String encoded) {
        JsonNode value = readJson(encoded);
        if (value == null || !value.isArray())
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        return java.util.stream.StreamSupport.stream(value.spliterator(), false)
                .map(JsonNode::asString)
                .map(NotifyEscalationService::parseUuid)
                .distinct()
                .toList();
    }

    private JsonNode readJson(String value) {
        if (value == null) return null;
        try {
            return mapper.readTree(value);
        } catch (JacksonException exception) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
    }

    private static UUID parseUuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException exception) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
    }

    private record MessageRow(
            UUID recipientId,
            String eventCode,
            String category,
            String title,
            String body,
            String docType,
            UUID docId,
            OffsetDateTime ackedAt,
            OffsetDateTime handledAt,
            UUID ruleId,
            String escalation) {}
}

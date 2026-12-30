package com.plant.eam.notify.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleNotifyEventDef;
import com.plant.eam.common.module.NotifyCategory;
import com.plant.eam.common.security.DocScopeApi;
import com.plant.eam.common.security.DocumentScope;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.lifecycle.spi.DocSummaryProvider;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyCommand;
import com.plant.eam.notify.api.NotifyDocumentRef;
import com.plant.eam.notify.api.NotifyEventCommand;
import com.plant.eam.notify.api.NotifyMessage;
import com.plant.eam.notify.api.NotifyPreference;
import com.plant.eam.notify.api.NotifyStreamApi;
import com.plant.eam.notify.api.NotifyStreamEvent;
import com.plant.eam.notify.domain.NotifyErrors;
import com.plant.eam.notify.spi.NotifyAppPushGateway;
import com.plant.eam.rule.api.ConditionEvaluator;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.schedule.api.ScheduleApi;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.WeekFields;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class NotifyService implements NotifyApi, NotifyStreamApi {

    private static final Set<String> PREFERENCE_CATEGORIES = Set.of("DUE", "RESULT");
    private static final Set<String> PREFERENCE_CHANNELS = Set.of("APP");

    private final JdbcTemplate jdbc;
    private final CurrentUserApi currentUser;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final NotifyEventCatalog eventCatalog;
    private final NotifyRecipientResolver recipients;
    private final NotifyTemplateRenderer renderer;
    private final NotifyTemplateValidator templateValidator;
    private final NotifyTimingPolicy timing;
    private final ConditionEvaluator conditions;
    private final ScheduleApi schedule;
    private final AuditApi audit;
    private final UserQueryApi users;
    private final UserScopeApi userScopes;
    private final List<DocScopeApi> documentScopes;
    private final ObjectProvider<DocSummaryProvider> documentSummaryProviders;
    private final NotifyAppPushGateway appPush;
    private final DingTalkDeliveryService dingtalk;
    private final Map<UUID, CopyOnWriteArrayList<Consumer<NotifyStreamEvent>>> subscribers =
            new ConcurrentHashMap<>();

    public NotifyService(
            JdbcTemplate jdbc,
            CurrentUserApi currentUser,
            Ids ids,
            Clock clock,
            ObjectMapper mapper,
            NotifyEventCatalog eventCatalog,
            NotifyRecipientResolver recipients,
            NotifyTemplateRenderer renderer,
            NotifyTemplateValidator templateValidator,
            NotifyTimingPolicy timing,
            ConditionEvaluator conditions,
            @Lazy ScheduleApi schedule,
            AuditApi audit,
            UserQueryApi users,
            UserScopeApi userScopes,
            List<DocScopeApi> documentScopes,
            ObjectProvider<DocSummaryProvider> documentSummaryProviders,
            NotifyAppPushGateway appPush,
            DingTalkDeliveryService dingtalk) {
        this.jdbc = jdbc;
        this.currentUser = currentUser;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
        this.eventCatalog = eventCatalog;
        this.recipients = recipients;
        this.renderer = renderer;
        this.templateValidator = templateValidator;
        this.timing = timing;
        this.conditions = conditions;
        this.schedule = schedule;
        this.audit = audit;
        this.users = users;
        this.userScopes = userScopes;
        this.documentScopes = List.copyOf(documentScopes);
        this.documentSummaryProviders = documentSummaryProviders;
        this.appPush = appPush;
        this.dingtalk = dingtalk;
    }

    /** Compatibility entry point retained for existing module API callers. */
    @Override
    @Transactional
    public void publish(NotifyCommand command) {
        publishFrom(command, null);
    }

    void publishFrom(NotifyCommand command, UUID source) {
        if (command == null
                || command.recipientId() == null
                || blank(command.eventCode())
                || blank(command.category())
                || blank(command.title())) {
            throw new BizException(NotifyErrors.INVALID_EVENT);
        }
        CreatedMessage created =
                createMessage(
                        command.recipientId(),
                        command.eventCode(),
                        command.category(),
                        command.title(),
                        command.body(),
                        command.docType(),
                        command.docId(),
                        null,
                        1,
                        false,
                        null);
        if (source != null) {
            jdbc.update(
                    "insert into sys.ntf_message_doc (message_id,doc_type,doc_id) select ?,doc_type,doc_id from sys.ntf_message_doc where message_id=? on conflict do nothing",
                    created.id(),
                    source);
        }
        registerMessageEvent(
                command.recipientId(),
                created.id(),
                command.eventCode(),
                command.category(),
                command.title(),
                command.docType(),
                command.docId(),
                1);
    }

    @Override
    @Transactional
    public void publishEvent(NotifyEventCommand command) {
        Map<String, Object> facts = eventCatalog.validateAndNormalize(command);
        String digest = payloadDigest(command, facts);
        int received =
                jdbc.update(
                        "insert into sys.ntf_event_receipt (event_id, event_code, payload_sha256, received_at) values (?, ?, ?, ?) on conflict (event_id) do nothing",
                        command.eventId(),
                        command.eventCode(),
                        digest,
                        timing.now());
        if (received == 0) {
            String previous =
                    jdbc.queryForObject(
                            "select payload_sha256 from sys.ntf_event_receipt where event_id = ?",
                            String.class,
                            command.eventId());
            if (!digest.equals(previous)) throw new BizException(NotifyErrors.INVALID_EVENT);
            return;
        }

        ModuleNotifyEventDef event = eventCatalog.require(command.eventCode());
        if (!event.handlesEventCodes().isEmpty()
                && command.docType() != null
                && command.docId() != null) {
            markHandled(event.handlesEventCodes(), command.docType(), command.docId());
        }
        for (RuleRow rule : rulesFor(command.eventCode())) {
            if (rule.condition() != null
                    && !rule.condition().isNull()
                    && !conditions.test(
                            rule.condition(),
                            new Facts(facts),
                            eventCatalog.facts(command.eventCode()))) {
                continue;
            }
            if (!advanceMatches(event, rule.advanceDays(), facts)) continue;
            sendRule(event, rule, facts, command.docType(), command.docId());
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<NotifyMessage> messages(
            UUID userId, int page, int size, Boolean unread, String category) {
        requireSelf(userId);
        validateFilter(page, size, category);
        return jdbc.query(
                "select id, event_code, category, title, body, doc_type, doc_id, created_at, read_at, merged_count, ack_required, acked_at, handled_at from sys.ntf_message where recipient_id = ? and (?::boolean is distinct from true or read_at is null) and (?::varchar is null or category = ?) order by created_at desc, id desc limit ? offset ?",
                (rs, rowNum) -> message(rs, userId),
                userId,
                unread,
                category,
                category,
                size,
                Math.multiplyExact((long) (page - 1), size));
    }

    @Override
    @Transactional(readOnly = true)
    public long totalMessages(UUID userId, Boolean unread, String category) {
        requireSelf(userId);
        validateFilter(1, 1, category);
        Long total =
                jdbc.queryForObject(
                        "select count(*) from sys.ntf_message where recipient_id = ? and (?::boolean is distinct from true or read_at is null) and (?::varchar is null or category = ?)",
                        Long.class,
                        userId,
                        unread,
                        category,
                        category);
        return total == null ? 0 : total;
    }

    @Override
    @Transactional
    public void markRead(UUID userId, UUID messageId) {
        requireSelf(userId);
        OffsetDateTime now = timing.now();
        int updated =
                jdbc.update(
                        "update sys.ntf_message set read_at = coalesce(read_at, ?), updated_at = ?, version = version + 1 where id = ? and recipient_id = ?",
                        now,
                        now,
                        messageId,
                        userId);
        if (updated == 0) throw new BizException(NotifyErrors.MESSAGE_NOT_FOUND);
    }

    @Override
    @Transactional
    public void acknowledge(UUID userId, UUID messageId) {
        requireSelf(userId);
        OffsetDateTime now = timing.now();
        int updated =
                jdbc.update(
                        "update sys.ntf_message set acked_at = ?, updated_at = ?, version = version + 1 where id = ? and recipient_id = ? and ack_required = true and acked_at is null and handled_at is null",
                        now,
                        now,
                        messageId,
                        userId);
        if (updated == 0) {
            if (!messageExists(userId, messageId))
                throw new BizException(NotifyErrors.MESSAGE_NOT_FOUND);
            throw new BizException(NotifyErrors.ACTION_CONFLICT);
        }
        UUID ruleId =
                jdbc.queryForObject(
                        "select rule_id from sys.ntf_message where id = ? and recipient_id = ?",
                        (rs, row) -> rs.getObject(1, UUID.class),
                        messageId,
                        userId);
        cancelEscalations(messageId, ruleId);
    }

    @Override
    @Transactional
    public void markAllRead(UUID userId) {
        requireSelf(userId);
        OffsetDateTime now = timing.now();
        jdbc.update(
                "update sys.ntf_message set read_at = ?, updated_at = ?, version = version + 1 where recipient_id = ? and read_at is null",
                now,
                now,
                userId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<NotifyPreference> preferences(UUID userId) {
        requireSelf(userId);
        return jdbc.query(
                "select category, channels from sys.ntf_user_pref where user_id = ? order by category",
                (rs, row) ->
                        new NotifyPreference(
                                rs.getString("category"), stringArray(rs.getArray("channels"))),
                userId);
    }

    @Override
    @Transactional
    public void savePreferences(UUID userId, List<NotifyPreference> preferences) {
        requireSelf(userId);
        if (preferences == null
                || preferences.stream()
                        .anyMatch(
                                preference ->
                                        preference == null
                                                || !PREFERENCE_CATEGORIES.contains(
                                                        preference.category())
                                                || !PREFERENCE_CHANNELS.containsAll(
                                                        preference.channels()))) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        OffsetDateTime now = timing.now();
        for (NotifyPreference preference : preferences) {
            jdbc.update(
                    connection -> {
                        var statement =
                                connection.prepareStatement(
                                        "insert into sys.ntf_user_pref (user_id, category, channels, created_at, updated_at, version) values (?, ?, ?, ?, ?, 0) on conflict (user_id, category) do update set channels = excluded.channels, updated_at = excluded.updated_at, version = sys.ntf_user_pref.version + 1");
                        statement.setObject(1, userId);
                        statement.setString(2, preference.category());
                        statement.setArray(
                                3,
                                connection.createArrayOf(
                                        "varchar", preference.channels().toArray()));
                        statement.setObject(4, now);
                        statement.setObject(5, now);
                        return statement;
                    });
        }
        CurrentUser actor = currentUser.current();
        audit.log(
                new AuditCommand(
                        "CONFIG",
                        "notify.preferences.save",
                        "notify",
                        null,
                        null,
                        actor.id(),
                        null,
                        "保存个人通知设置",
                        Map.of(
                                "categories",
                                preferences.stream()
                                        .map(NotifyPreference::category)
                                        .sorted()
                                        .toList())));
    }

    @Override
    @Transactional
    public void publishTest(
            UUID ruleId, UUID recipientId, String eventCode, String title, String body) {
        if (ruleId == null || recipientId == null || blank(eventCode) || blank(title)) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        CreatedMessage created =
                createMessage(
                        recipientId,
                        "notify.rule-test",
                        NotifyCategory.RESULT.name(),
                        "【规则试发】" + title,
                        body,
                        null,
                        null,
                        ruleId,
                        1,
                        false,
                        null);
        registerMessageEvent(
                recipientId,
                created.id(),
                "notify.rule-test",
                NotifyCategory.RESULT.name(),
                "【规则试发】" + title,
                null,
                null,
                1);
    }

    @Override
    public AutoCloseable subscribe(UUID userId, Consumer<NotifyStreamEvent> consumer) {
        // 旧标签页退订与新连接注册按用户互斥，避免从映射中移除刚加入的连接。
        subscribers.compute(
                userId,
                (id, listeners) -> {
                    if (listeners == null) listeners = new CopyOnWriteArrayList<>();
                    listeners.add(consumer);
                    return listeners;
                });
        return () -> unsubscribe(userId, consumer);
    }

    private void unsubscribe(UUID userId, Consumer<NotifyStreamEvent> consumer) {
        subscribers.computeIfPresent(
                userId,
                (id, listeners) -> {
                    listeners.remove(consumer);
                    return listeners.isEmpty() ? null : listeners;
                });
    }

    /** Invoked by the persistent repeat task; completion events cancel this task by message id. */
    @Transactional
    public void repeat(UUID messageId) {
        List<RepeatRow> rows =
                jdbc.query(
                        "select m.recipient_id, m.event_code, m.category, m.title, m.body, m.doc_type, m.doc_id, m.rule_id, r.repeat_minutes, r.channels, m.ack_required from sys.ntf_message m join sys.ntf_rule r on r.id = m.rule_id where m.id = ? and m.handled_at is null and m.rule_id is not null and r.frequency = 'REPEAT'",
                        (rs, row) ->
                                new RepeatRow(
                                        rs.getObject("recipient_id", UUID.class),
                                        rs.getString("event_code"),
                                        rs.getString("category"),
                                        rs.getString("title"),
                                        rs.getString("body"),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class),
                                        rs.getObject("rule_id", UUID.class),
                                        rs.getInt("repeat_minutes"),
                                        stringArray(rs.getArray("channels")),
                                        rs.getBoolean("ack_required")),
                        messageId);
        if (rows.isEmpty()) return;
        RepeatRow row = rows.getFirst();
        insertInAppDelivery(messageId, timing.now());
        registerMessageEvent(
                row.recipientId(),
                messageId,
                row.eventCode(),
                row.category(),
                row.title(),
                row.docType(),
                row.docId(),
                1);
        createDeliveries(
                messageId,
                row.recipientId(),
                row.eventCode(),
                row.category(),
                row.channels(),
                "REPEAT",
                true,
                row.docType(),
                row.docId());
        schedule.scheduleOnce(
                "notify.repeat",
                messageId,
                timing.now().plusMinutes(row.repeatMinutes()),
                Map.of("messageId", messageId.toString()));
    }

    @Transactional
    public void dispatchDue() {
        OffsetDateTime now = timing.now();
        List<UUID> browserUsers = onlineBrowserUsers();
        List<UUID> appUsers = List.copyOf(appPush.onlineUserIds());
        List<DeliveryRow> due =
                jdbc.query(
                        connection -> {
                            PreparedStatement statement =
                                    connection.prepareStatement(
                                            "select d.id, d.message_id, d.channel, m.recipient_id, m.event_code, m.category, m.title, m.body, m.doc_type, m.doc_id, m.merged_count from sys.ntf_delivery d join sys.ntf_message m on m.id = d.message_id left join sys.ntf_rule r on r.id = m.rule_id where d.status in ('PENDING','DEFERRED') and d.scheduled_at <= ? and coalesce(r.frequency, 'ONCE') <> 'DAILY_DIGEST' and ((d.channel = 'BROWSER' and m.recipient_id = any (?::uuid[])) or (d.channel = 'APP' and m.recipient_id = any (?::uuid[]))) order by d.scheduled_at, d.created_at limit 100 for update of d skip locked");
                            statement.setObject(1, now);
                            statement.setArray(
                                    2,
                                    connection.createArrayOf(
                                            "uuid", browserUsers.toArray(UUID[]::new)));
                            statement.setArray(
                                    3,
                                    connection.createArrayOf(
                                            "uuid", appUsers.toArray(UUID[]::new)));
                            return statement;
                        },
                        NotifyService::deliveryRow);
        for (DeliveryRow row : due) dispatch(row, now);
        dingtalk.enqueueDue(false);
        dingtalk.enqueuePolls();
    }

    @Transactional
    public void replayApp(UUID userId) {
        replayChannel(userId, "APP");
    }

    @Transactional
    public void replayBrowser(UUID userId) {
        replayChannel(userId, "BROWSER");
    }

    private void replayChannel(UUID userId, String channel) {
        if (userId == null) return;
        boolean online =
                "APP".equals(channel)
                        ? appPush.onlineUserIds().contains(userId)
                        : subscribers.containsKey(userId);
        if (!online) return;
        OffsetDateTime now = timing.now();
        List<DeliveryRow> due =
                jdbc.query(
                        "select d.id, d.message_id, d.channel, m.recipient_id, m.event_code, m.category, m.title, m.body, m.doc_type, m.doc_id, m.merged_count from sys.ntf_delivery d join sys.ntf_message m on m.id = d.message_id left join sys.ntf_rule r on r.id = m.rule_id where d.channel = ? and d.status in ('PENDING','DEFERRED') and d.scheduled_at <= ? and coalesce(r.frequency, 'ONCE') <> 'DAILY_DIGEST' and m.recipient_id = ? order by d.scheduled_at, d.created_at limit 500 for update of d skip locked",
                        NotifyService::deliveryRow,
                        channel,
                        now,
                        userId);
        for (DeliveryRow row : due) dispatch(row, now);

        List<DeliveryRow> digestRows =
                jdbc.query(
                        "select d.id, d.message_id, d.channel, m.recipient_id, m.event_code, m.category, m.title, m.body, m.doc_type, m.doc_id, m.merged_count from sys.ntf_delivery d join sys.ntf_message m on m.id = d.message_id join sys.ntf_rule r on r.id = m.rule_id where d.channel = ? and d.status in ('PENDING','DEFERRED') and d.scheduled_at <= ? and r.frequency = 'DAILY_DIGEST' and m.recipient_id = ? order by d.created_at limit 1000 for update of d skip locked",
                        NotifyService::deliveryRow,
                        channel,
                        now,
                        userId);
        if (!digestRows.isEmpty()) {
            List<UUID> messageIds =
                    digestRows.stream().map(DeliveryRow::messageId).distinct().toList();
            NotifyStreamEvent event =
                    streamEvent(
                            messageIds.getFirst(),
                            "notify.digest",
                            Map.of("messageIds", messageIds, "count", messageIds.size()),
                            now);
            boolean delivered =
                    "BROWSER".equals(channel) ? send(userId, event) : appPush.send(userId, event);
            if (delivered) {
                for (DeliveryRow row : digestRows) markDelivered(row.id(), now);
            } else {
                for (DeliveryRow row : digestRows) markDeliveryFailed(row.id(), now);
            }
        }
    }

    @Transactional
    public void dispatchDigest() {
        dingtalk.enqueueDue(true);
        OffsetDateTime now = timing.now();
        List<UUID> browserUsers = onlineBrowserUsers();
        List<UUID> appUsers = List.copyOf(appPush.onlineUserIds());
        List<DeliveryRow> due =
                jdbc.query(
                        connection -> {
                            PreparedStatement statement =
                                    connection.prepareStatement(
                                            "select d.id, d.message_id, d.channel, m.recipient_id, m.event_code, m.category, m.title, m.body, m.doc_type, m.doc_id, m.merged_count from sys.ntf_delivery d join sys.ntf_message m on m.id = d.message_id join sys.ntf_rule r on r.id = m.rule_id where d.status in ('PENDING','DEFERRED') and d.scheduled_at <= ? and r.frequency = 'DAILY_DIGEST' and ((d.channel = 'BROWSER' and m.recipient_id = any (?::uuid[])) or (d.channel = 'APP' and m.recipient_id = any (?::uuid[]))) order by m.recipient_id, d.channel, d.created_at limit 1000 for update of d skip locked");
                            statement.setObject(1, now);
                            statement.setArray(
                                    2,
                                    connection.createArrayOf(
                                            "uuid", browserUsers.toArray(UUID[]::new)));
                            statement.setArray(
                                    3,
                                    connection.createArrayOf(
                                            "uuid", appUsers.toArray(UUID[]::new)));
                            return statement;
                        },
                        NotifyService::deliveryRow);
        Map<DigestKey, List<DeliveryRow>> batches =
                due.stream()
                        .collect(
                                Collectors.groupingBy(
                                        row -> new DigestKey(row.recipientId(), row.channel()),
                                        LinkedHashMap::new,
                                        Collectors.toList()));
        for (Map.Entry<DigestKey, List<DeliveryRow>> entry : batches.entrySet()) {
            List<UUID> messageIds =
                    entry.getValue().stream().map(DeliveryRow::messageId).distinct().toList();
            NotifyStreamEvent event =
                    streamEvent(
                            messageIds.getFirst(),
                            "notify.digest",
                            Map.of("messageIds", messageIds, "count", messageIds.size()),
                            now);
            boolean delivered =
                    "BROWSER".equals(entry.getKey().channel())
                            ? send(entry.getKey().recipientId(), event)
                            : appPush.send(entry.getKey().recipientId(), event);
            if (delivered) {
                for (DeliveryRow row : entry.getValue()) markDelivered(row.id(), now);
            } else {
                for (DeliveryRow row : entry.getValue()) markDeliveryFailed(row.id(), now);
            }
        }
    }

    private void sendRule(
            ModuleNotifyEventDef event,
            RuleRow rule,
            Map<String, Object> facts,
            String docType,
            UUID docId) {
        TemplateRow template = loadTemplate(rule.templateCode());
        templateValidator.validate(
                template.titleTemplate(),
                template.bodyTemplate(),
                template.maskedTemplate(),
                event);
        if (rule.channels().contains("DINGTALK") && blank(template.maskedTemplate())) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        List<UserRef> resolved = recipients.resolve(rule.recipients(), facts, docType, docId);
        for (UserRef recipient : resolved) {
            Map<String, Object> values = new LinkedHashMap<>(facts);
            String title = renderer.render(template.titleTemplate(), values);
            String body = renderer.render(template.bodyTemplate(), values);
            String mergeKey = mergeKey(rule.mergeKeyExpression(), event, facts);
            CreatedMessage created =
                    createMessage(
                            recipient.id(),
                            event.code(),
                            event.category().name(),
                            title,
                            body,
                            docType,
                            docId,
                            rule.id(),
                            1,
                            rule.ackRequired(),
                            mergeKey);
            if (created.mergedCount() > 1) {
                if (facts.containsKey("count")) values.put("count", created.mergedCount());
                title = renderer.render(template.titleTemplate(), values);
                body = renderer.render(template.bodyTemplate(), values);
                jdbc.update(
                        "update sys.ntf_message set title = ?, body = ? where id = ?",
                        title,
                        body,
                        created.id());
                jdbc.update(
                        "update sys.ntf_message set masked_body = ? where id = ?",
                        blank(template.maskedTemplate())
                                ? null
                                : renderer.render(template.maskedTemplate(), values),
                        created.id());
                addDocument(created.id(), docType, docId);
                registerMessageEvent(
                        recipient.id(),
                        created.id(),
                        event.code(),
                        event.category().name(),
                        title,
                        docType,
                        docId,
                        created.mergedCount());
                continue;
            }
            jdbc.update(
                    "update sys.ntf_message set masked_body = ? where id = ?",
                    blank(template.maskedTemplate())
                            ? null
                            : renderer.render(template.maskedTemplate(), values),
                    created.id());
            addDocument(created.id(), docType, docId);
            createDeliveries(
                    created.id(),
                    recipient.id(),
                    event.code(),
                    event.category().name(),
                    rule.channels(),
                    rule.frequency(),
                    rule.respectQuiet(),
                    docType,
                    docId);
            scheduleRepeat(created.id(), rule);
            scheduleEscalations(created.id(), rule, facts, docType, docId);
        }
    }

    private CreatedMessage createMessage(
            UUID recipientId,
            String eventCode,
            String category,
            String title,
            String body,
            String docType,
            UUID docId,
            UUID ruleId,
            int mergedCount,
            boolean ackRequired,
            String mergeKey) {
        OffsetDateTime now = timing.now();
        UUID id;
        int count;
        if (mergeKey == null) {
            id = ids.newId();
            jdbc.update(
                    "insert into sys.ntf_message (id, created_at, updated_at, version, recipient_id, event_code, category, rule_id, title, body, doc_type, doc_id, merged_count, ack_required, escalation_level) values (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)",
                    id,
                    now,
                    now,
                    recipientId,
                    eventCode,
                    category,
                    ruleId,
                    title,
                    body,
                    docType,
                    docId,
                    mergedCount,
                    ackRequired);
            count = mergedCount;
        } else {
            MessageInsert inserted =
                    jdbc.queryForObject(
                            "insert into sys.ntf_message (id, created_at, updated_at, version, recipient_id, event_code, category, rule_id, title, body, doc_type, doc_id, merge_key, merged_count, ack_required, escalation_level) values (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, 0) on conflict (recipient_id, event_code, merge_key) where merge_key is not null and handled_at is null do update set title = excluded.title, body = excluded.body, updated_at = excluded.updated_at, version = sys.ntf_message.version + 1, merged_count = sys.ntf_message.merged_count + 1 returning id, merged_count",
                            (rs, row) ->
                                    new MessageInsert(
                                            rs.getObject("id", UUID.class),
                                            rs.getInt("merged_count")),
                            ids.newId(),
                            now,
                            now,
                            recipientId,
                            eventCode,
                            category,
                            ruleId,
                            title,
                            body,
                            docType,
                            docId,
                            mergeKey,
                            ackRequired);
            id = inserted.id();
            count = inserted.mergedCount();
        }
        if (count == 1) insertInAppDelivery(id, now);
        return new CreatedMessage(id, count);
    }

    private void createDeliveries(
            UUID messageId,
            UUID recipientId,
            String eventCode,
            String category,
            List<String> channels,
            String frequency,
            boolean respectQuiet,
            String docType,
            UUID docId) {
        OffsetDateTime now = timing.now();
        NotifyCategory parsedCategory = parseCategory(category);
        for (String channel : channels) {
            if ("APP".equals(channel) && isPreferenceOptedOut(recipientId, parsedCategory))
                continue;
            OffsetDateTime scheduledAt =
                    timing.scheduledAt(parsedCategory, frequency, respectQuiet);
            String status = scheduledAt.isAfter(now) ? "DEFERRED" : "PENDING";
            jdbc.update(
                    "insert into sys.ntf_delivery (id, created_at, updated_at, version, message_id, channel, status, scheduled_at, attempts) values (?, ?, ?, 0, ?, ?, ?, ?, 0)",
                    ids.newId(),
                    now,
                    now,
                    messageId,
                    channel,
                    status,
                    scheduledAt);
        }
    }

    private void insertInAppDelivery(UUID messageId, OffsetDateTime now) {
        jdbc.update(
                "insert into sys.ntf_delivery (id, created_at, updated_at, version, message_id, channel, status, scheduled_at, sent_at, attempts) values (?, ?, ?, 0, ?, 'INAPP', 'SENT', ?, ?, 1)",
                ids.newId(),
                now,
                now,
                messageId,
                now,
                now);
    }

    private void dispatch(DeliveryRow row, OffsetDateTime now) {
        var access = visibility(row.messageId(), row.recipientId(), row.docType(), row.docId());
        NotifyStreamEvent event =
                streamEvent(
                        row.messageId(),
                        "BROWSER".equals(row.channel()) ? "notify.browser" : "notify.app",
                        Map.of(
                                "eventCode",
                                row.eventCode(),
                                "category",
                                row.category(),
                                "title",
                                access.all() ? row.title() : HIDDEN_TITLE,
                                "body",
                                access.all() ? (row.body() == null ? "" : row.body()) : HIDDEN_BODY,
                                "docType",
                                !access.primary() || row.docType() == null ? "" : row.docType(),
                                "docId",
                                !access.primary() || row.docId() == null
                                        ? ""
                                        : row.docId().toString(),
                                "mergedCount",
                                row.mergedCount()),
                        now);
        boolean delivered =
                "BROWSER".equals(row.channel())
                        ? send(row.recipientId(), event)
                        : "APP".equals(row.channel()) && appPush.send(row.recipientId(), event);
        if (delivered) markDelivered(row.id(), now);
        else markDeliveryFailed(row.id(), now);
    }

    private void markDelivered(UUID deliveryId, OffsetDateTime now) {
        jdbc.update(
                "update sys.ntf_delivery set status = 'SENT', sent_at = ?, attempts = attempts + 1, updated_at = ?, version = version + 1 where id = ?",
                now,
                now,
                deliveryId);
    }

    private void markDeliveryFailed(UUID deliveryId, OffsetDateTime now) {
        jdbc.update(
                "update sys.ntf_delivery set attempts = attempts + 1, error = '渠道发送失败', updated_at = ?, version = version + 1 where id = ? and status in ('PENDING','DEFERRED')",
                now,
                deliveryId);
    }

    private void scheduleRepeat(UUID messageId, RuleRow rule) {
        if (!"REPEAT".equals(rule.frequency())) return;
        if (rule.repeatMinutes() == null || rule.repeatMinutes() <= 0) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        schedule.scheduleOnce(
                "notify.repeat",
                messageId,
                timing.now().plusMinutes(rule.repeatMinutes()),
                Map.of("messageId", messageId.toString()));
    }

    private void scheduleEscalations(
            UUID messageId, RuleRow rule, Map<String, Object> facts, String docType, UUID docId) {
        JsonNode steps = rule.escalation();
        if (steps == null || !steps.isArray()) return;
        for (int level = 0; level < steps.size(); level++) {
            JsonNode step = steps.get(level);
            List<UserRef> targetUsers =
                    recipients.resolve(step.path("recipients"), facts, docType, docId);
            String recipientIds =
                    json(targetUsers.stream().map(user -> user.id().toString()).toList());
            int afterMinutes = step.path("afterMinutes").intValue();
            UUID taskId = escalationTaskId(messageId, level);
            schedule.scheduleOnce(
                    "notify.escalation",
                    taskId,
                    timing.now().plusMinutes(afterMinutes),
                    Map.of(
                            "messageId",
                            messageId.toString(),
                            "level",
                            Integer.toString(level),
                            "recipientIds",
                            recipientIds));
        }
    }

    private void cancelEscalations(UUID messageId, UUID ruleId) {
        if (ruleId == null) return;
        Integer count =
                jdbc.queryForObject(
                        "select case when jsonb_typeof(escalation) = 'array' then jsonb_array_length(escalation) else 0 end from sys.ntf_rule where id = ?",
                        Integer.class,
                        ruleId);
        for (int level = 0; level < (count == null ? 0 : count); level++) {
            schedule.cancelOneTime("notify.escalation", escalationTaskId(messageId, level));
        }
    }

    private void markHandled(List<String> handledCodes, String docType, UUID docId) {
        OffsetDateTime now = timing.now();
        List<HandledRow> messages =
                jdbc.query(
                        "select id, rule_id from sys.ntf_message where doc_type = ? and doc_id = ? and event_code = any (?) and handled_at is null for update",
                        statement -> {
                            statement.setString(1, docType);
                            statement.setObject(2, docId);
                            statement.setArray(
                                    3,
                                    statement
                                            .getConnection()
                                            .createArrayOf("varchar", handledCodes.toArray()));
                        },
                        (rs, row) ->
                                new HandledRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("rule_id", UUID.class)));
        jdbc.update(
                "update sys.ntf_message set handled_at = ?, updated_at = ?, version = version + 1 where doc_type = ? and doc_id = ? and event_code = any (?) and handled_at is null",
                statement -> {
                    statement.setObject(1, now);
                    statement.setObject(2, now);
                    statement.setString(3, docType);
                    statement.setObject(4, docId);
                    statement.setArray(
                            5,
                            statement
                                    .getConnection()
                                    .createArrayOf("varchar", handledCodes.toArray()));
                });
        for (HandledRow message : messages) {
            schedule.cancelOneTime("notify.repeat", message.id());
            cancelEscalations(message.id(), message.ruleId());
            jdbc.update(
                    "update sys.ntf_delivery set status = 'SKIPPED', updated_at = ?, version = version + 1 where message_id = ? and status in ('PENDING','DEFERRED')",
                    now,
                    message.id());
        }
    }

    private List<RuleRow> rulesFor(String eventCode) {
        return jdbc.query(
                "select id, event_code, condition, recipients, channels, advance_days, frequency, repeat_minutes, escalation, ack_required, respect_quiet, template_code, merge_key_expr from sys.ntf_rule where event_code = ? and enabled = true order by name, id",
                (rs, row) ->
                        new RuleRow(
                                rs.getObject("id", UUID.class),
                                rs.getString("event_code"),
                                readJson(rs.getString("condition")),
                                readJson(rs.getString("recipients")),
                                stringArray(rs.getArray("channels")),
                                integerArray(rs.getArray("advance_days")),
                                rs.getString("frequency"),
                                (Integer) rs.getObject("repeat_minutes"),
                                readJson(rs.getString("escalation")),
                                rs.getBoolean("ack_required"),
                                rs.getBoolean("respect_quiet"),
                                rs.getString("template_code"),
                                rs.getString("merge_key_expr")),
                eventCode);
    }

    private TemplateRow loadTemplate(String code) {
        return jdbc
                .query(
                        "select title_tpl, body_tpl, masked_tpl from sys.ntf_template where code = ?",
                        (rs, row) ->
                                new TemplateRow(
                                        rs.getString("title_tpl"),
                                        rs.getString("body_tpl"),
                                        rs.getString("masked_tpl")),
                        code)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(NotifyErrors.INVALID_CONFIGURATION));
    }

    private boolean advanceMatches(
            ModuleNotifyEventDef event, List<Integer> advanceDays, Map<String, Object> facts) {
        if (advanceDays == null || advanceDays.isEmpty()) return true;
        if (!event.dueEvent()) throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        Object due = facts.get("dueDate");
        LocalDate dueDate = due instanceof LocalDate date ? date : LocalDate.parse(due.toString());
        long days =
                java.time.temporal.ChronoUnit.DAYS.between(
                        LocalDate.ofInstant(clock.instant(), timing.zone()), dueDate);
        return advanceDays.contains(Math.toIntExact(days));
    }

    private String mergeKey(
            String expression, ModuleNotifyEventDef event, Map<String, Object> facts) {
        if (expression == null || expression.isBlank()) return null;
        List<String> parts = new ArrayList<>();
        for (String token : expression.split("\\+", -1)) {
            String key = token.trim();
            if (key.equals("event.code")) {
                parts.add(event.code());
            } else if (key.equals("week")) {
                Object due = facts.get("dueDate");
                LocalDate date =
                        due instanceof LocalDate value
                                ? value
                                : LocalDate.ofInstant(clock.instant(), timing.zone());
                WeekFields weekFields = WeekFields.ISO;
                parts.add(
                        "%04d-W%02d"
                                .formatted(
                                        date.get(weekFields.weekBasedYear()),
                                        date.get(weekFields.weekOfWeekBasedYear())));
            } else if (facts.containsKey(key)) {
                parts.add(String.valueOf(facts.get(key)));
            } else {
                throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
            }
        }
        return String.join("|", parts);
    }

    private boolean isPreferenceOptedOut(UUID userId, NotifyCategory category) {
        if (!PREFERENCE_CATEGORIES.contains(category.name())) return false;
        List<Boolean> rows =
                jdbc.query(
                        "select 'APP' = any(channels) from sys.ntf_user_pref where user_id = ? and category = ?",
                        (rs, row) -> rs.getBoolean(1),
                        userId,
                        category.name());
        return !rows.isEmpty() && !rows.getFirst();
    }

    private NotifyMessage message(java.sql.ResultSet rs, UUID userId) throws java.sql.SQLException {
        UUID id = rs.getObject("id", UUID.class);
        String docType = rs.getString("doc_type");
        UUID docId = rs.getObject("doc_id", UUID.class);
        var access = visibility(id, userId, docType, docId);
        if (!access.primary()) {
            docType = null;
            docId = null;
        }
        List<NotifyDocumentRef> documents = access.visible().stream().map(this::withRoute).toList();
        OffsetDateTime readAt = rs.getObject("read_at", OffsetDateTime.class);
        OffsetDateTime ackedAt = rs.getObject("acked_at", OffsetDateTime.class);
        OffsetDateTime handledAt = rs.getObject("handled_at", OffsetDateTime.class);
        boolean ackRequired = rs.getBoolean("ack_required");
        List<String> actions = new ArrayList<>();
        if (readAt == null) actions.add("read");
        if (ackRequired && ackedAt == null && handledAt == null) actions.add("ack");
        if (documents.stream().anyMatch(document -> !blank(document.route()))) actions.add("open");
        return new NotifyMessage(
                id,
                rs.getString("event_code"),
                rs.getString("category"),
                access.all() ? rs.getString("title") : HIDDEN_TITLE,
                access.all() ? rs.getString("body") : HIDDEN_BODY,
                docType,
                docId,
                rs.getObject("created_at", OffsetDateTime.class),
                readAt,
                rs.getInt("merged_count"),
                ackRequired,
                ackedAt,
                handledAt,
                documents,
                actions);
    }

    private static final String HIDDEN_TITLE = "业务通知";
    private static final String HIDDEN_BODY = "相关内容当前不可查看";

    private record Visibility(boolean primary, boolean all, List<NotifyDocumentRef> visible) {}

    // Q-634：合并题文可能来自任意来源。不能分离时仅保留仍可见的单据入口。
    private Visibility visibility(UUID messageId, UUID userId, String type, UUID id) {
        boolean primary = (id == null && type == null) || canReadDocument(userId, type, id);
        var refs =
                jdbc.query(
                        "select doc_type, doc_id from sys.ntf_message_doc where message_id = ? order by doc_type, doc_id",
                        (rs, n) ->
                                new NotifyDocumentRef(
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class),
                                        null),
                        messageId);
        var visible =
                refs.stream()
                        .filter(
                                doc ->
                                        doc.docId().equals(id) && doc.docType().equals(type)
                                                ? primary
                                                : canReadDocument(
                                                        userId, doc.docType(), doc.docId()))
                        .toList();
        return new Visibility(primary, primary && visible.size() == refs.size(), visible);
    }

    private NotifyDocumentRef withRoute(NotifyDocumentRef document) {
        List<DocSummaryProvider> providers =
                documentSummaryProviders
                        .orderedStream()
                        .filter(provider -> provider.docType().equals(document.docType()))
                        .toList();
        if (providers.size() > 1) {
            throw new IllegalStateException("通知单据摘要提供方重复：" + document.docType());
        }
        DocSummaryProvider provider = providers.isEmpty() ? null : providers.getFirst();
        if (provider == null) return document;
        var summary = provider.summary(document.docId());
        return summary == null
                ? document
                : new NotifyDocumentRef(document.docType(), document.docId(), summary.route());
    }

    private boolean canReadDocument(UUID userId, String docType, UUID docId) {
        if (docType == null || docId == null) return false;
        DocScopeApi provider =
                documentScopes.stream()
                        .filter(scope -> scope.docType().equals(docType))
                        .findFirst()
                        .orElse(null);
        if (provider == null) return false;
        DocumentScope document = provider.scopeOf(docId).orElse(null);
        if (document == null) return false;
        ScopeFilter filter = userScopes.scopeOf(userId, docType, false);
        return filter.includesDocument(docId, document, false);
    }

    private void addDocument(UUID messageId, String docType, UUID docId) {
        if (docType == null || docId == null) return;
        jdbc.update(
                "insert into sys.ntf_message_doc (message_id, doc_type, doc_id) values (?, ?, ?) on conflict (message_id, doc_type, doc_id) do nothing",
                messageId,
                docType,
                docId);
    }

    private void registerMessageEvent(
            UUID recipientId,
            UUID messageId,
            String eventCode,
            String category,
            String title,
            String docType,
            UUID docId,
            int mergedCount) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventCode", eventCode);
        payload.put("category", category);
        payload.put("title", title);
        payload.put("docType", docType);
        payload.put("docId", docId);
        payload.put("mergedCount", mergedCount);
        afterCommit(
                () -> {
                    var access = visibility(messageId, recipientId, docType, docId);
                    if (!access.all()) payload.put("title", HIDDEN_TITLE);
                    if (!access.primary()) {
                        payload.put("docType", null);
                        payload.put("docId", null);
                    }
                    send(
                            recipientId,
                            streamEvent(messageId, "notify.message", payload, timing.now()));
                });
    }

    private NotifyStreamEvent streamEvent(
            UUID id, String type, Map<String, Object> payload, OffsetDateTime createdAt) {
        return new NotifyStreamEvent(type, id, createdAt, payload);
    }

    private void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            action.run();
                        }
                    });
        } else {
            action.run();
        }
    }

    private boolean send(UUID userId, NotifyStreamEvent event) {
        List<Consumer<NotifyStreamEvent>> listeners = subscribers.get(userId);
        if (listeners == null || listeners.isEmpty()) return false;
        boolean delivered = false;
        for (Consumer<NotifyStreamEvent> listener : listeners) {
            try {
                listener.accept(event);
                delivered = true;
            } catch (RuntimeException exception) {
                unsubscribe(userId, listener);
            }
        }
        return delivered;
    }

    private List<UUID> onlineBrowserUsers() {
        return List.copyOf(subscribers.keySet());
    }

    private static DeliveryRow deliveryRow(java.sql.ResultSet rs, int row)
            throws java.sql.SQLException {
        return new DeliveryRow(
                rs.getObject("id", UUID.class),
                rs.getObject("message_id", UUID.class),
                rs.getString("channel"),
                rs.getObject("recipient_id", UUID.class),
                rs.getString("event_code"),
                rs.getString("category"),
                rs.getString("title"),
                rs.getString("body"),
                rs.getString("doc_type"),
                rs.getObject("doc_id", UUID.class),
                rs.getInt("merged_count"));
    }

    private UUID requireSelf(UUID userId) {
        CurrentUser actor = currentUser.current();
        if (userId == null || !actor.id().equals(userId)) {
            throw new BizException(NotifyErrors.MESSAGE_NOT_FOUND);
        }
        return actor.id();
    }

    private boolean messageExists(UUID userId, UUID messageId) {
        Integer count =
                jdbc.queryForObject(
                        "select count(*) from sys.ntf_message where id = ? and recipient_id = ?",
                        Integer.class,
                        messageId,
                        userId);
        return count != null && count > 0;
    }

    private void validateFilter(int page, int size, String category) {
        if (page < 1
                || size < 1
                || size > 500 // hardcode-ok: 04 接口分页契约规定 size 最大为 500。
                || category != null && !isCategory(category)) {
            throw new BizException(NotifyErrors.INVALID_EVENT);
        }
    }

    private static boolean isCategory(String value) {
        try {
            NotifyCategory.valueOf(value);
            return true;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static NotifyCategory parseCategory(String value) {
        try {
            return NotifyCategory.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw new BizException(NotifyErrors.INVALID_EVENT);
        }
    }

    private String payloadDigest(NotifyEventCommand command, Map<String, Object> facts) {
        try {
            Map<String, Object> canonical = new TreeMap<>();
            canonical.put("eventCode", command.eventCode());
            canonical.put("variables", new TreeMap<>(facts));
            canonical.put("docType", command.docType());
            canonical.put("docId", command.docId());
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(mapper.writeValueAsBytes(canonical));
            return HexFormat.of().formatHex(digest);
        } catch (JacksonException exception) {
            throw new BizException(NotifyErrors.INVALID_EVENT);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK 未提供 SHA-256", exception);
        }
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
    }

    private JsonNode readJson(String value) {
        if (value == null) return null;
        try {
            return mapper.readTree(value);
        } catch (JacksonException exception) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
    }

    private static List<String> stringArray(java.sql.Array array) throws java.sql.SQLException {
        if (array == null) return List.of();
        Object[] values = (Object[]) array.getArray();
        List<String> result = new ArrayList<>(values.length);
        for (Object value : values) result.add(value.toString());
        return List.copyOf(result);
    }

    private static List<Integer> integerArray(java.sql.Array array) throws java.sql.SQLException {
        if (array == null) return null;
        Object[] values = (Object[]) array.getArray();
        List<Integer> result = new ArrayList<>(values.length);
        for (Object value : values) result.add(((Number) value).intValue());
        return List.copyOf(result);
    }

    private static UUID escalationTaskId(UUID messageId, int level) {
        return level == 0
                ? messageId
                : UUID.nameUUIDFromBytes(
                        ("notify-escalation:" + messageId + ":" + level)
                                .getBytes(StandardCharsets.UTF_8));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private record RuleRow(
            UUID id,
            String eventCode,
            JsonNode condition,
            JsonNode recipients,
            List<String> channels,
            List<Integer> advanceDays,
            String frequency,
            Integer repeatMinutes,
            JsonNode escalation,
            boolean ackRequired,
            boolean respectQuiet,
            String templateCode,
            String mergeKeyExpression) {}

    private record TemplateRow(String titleTemplate, String bodyTemplate, String maskedTemplate) {}

    private record CreatedMessage(UUID id, int mergedCount) {}

    private record MessageInsert(UUID id, int mergedCount) {}

    private record HandledRow(UUID id, UUID ruleId) {}

    private record DigestKey(UUID recipientId, String channel) {}

    private record RepeatRow(
            UUID recipientId,
            String eventCode,
            String category,
            String title,
            String body,
            String docType,
            UUID docId,
            UUID ruleId,
            int repeatMinutes,
            List<String> channels,
            boolean ackRequired) {}

    private record DeliveryRow(
            UUID id,
            UUID messageId,
            String channel,
            UUID recipientId,
            String eventCode,
            String category,
            String title,
            String body,
            String docType,
            UUID docId,
            int mergedCount) {}
}

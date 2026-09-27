package com.plant.eam.notify.app;

import com.plant.eam.common.Ids;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyCommand;
import com.plant.eam.notify.api.NotifyMessage;
import com.plant.eam.notify.api.NotifyStreamApi;
import com.plant.eam.notify.api.NotifyStreamEvent;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class NotifyService implements NotifyApi, NotifyStreamApi {

    private final JdbcTemplate jdbcTemplate;
    private final CurrentUserApi currentUserApi;
    private final Ids ids;
    private final Clock clock;
    private final Map<UUID, CopyOnWriteArrayList<Consumer<NotifyStreamEvent>>> subscribers =
            new ConcurrentHashMap<>();

    public NotifyService(
            JdbcTemplate jdbcTemplate, CurrentUserApi currentUserApi, Ids ids, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.currentUserApi = currentUserApi;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void publish(NotifyCommand command) {
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.ntf_message (id, created_at, updated_at, version, recipient_id, event_code, category, title, body, doc_type, doc_id, merged_count, ack_required, escalation_level) values (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, 1, false, 0)",
                id,
                now,
                now,
                command.recipientId(),
                command.eventCode(),
                command.category(),
                command.title(),
                command.body(),
                command.docType(),
                command.docId());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventCode", command.eventCode());
        payload.put("category", command.category());
        payload.put("title", command.title());
        payload.put("docType", command.docType());
        payload.put("docId", command.docId());
        NotifyStreamEvent event = new NotifyStreamEvent("notify.message", id, now, payload);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            send(command.recipientId(), event);
                        }
                    });
        } else {
            send(command.recipientId(), event);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<NotifyMessage> messages(UUID userId, int page, int size) {
        CurrentUser current = currentUserApi.current();
        if (!current.id().equals(userId)) {
            throw new org.springframework.security.access.AccessDeniedException("只能查看自己的站内消息");
        }
        return jdbcTemplate.query(
                "select id, event_code, category, title, body, doc_type, doc_id, created_at, read_at from sys.ntf_message where recipient_id = ? order by created_at desc limit ? offset ?",
                (rs, rowNum) ->
                        new NotifyMessage(
                                rs.getObject("id", UUID.class),
                                rs.getString("event_code"),
                                rs.getString("category"),
                                rs.getString("title"),
                                rs.getString("body"),
                                rs.getString("doc_type"),
                                rs.getObject("doc_id", UUID.class),
                                rs.getObject("created_at", OffsetDateTime.class),
                                rs.getObject("read_at", OffsetDateTime.class)),
                userId,
                size,
                Math.multiplyExact((long) (page - 1), size));
    }

    @Transactional(readOnly = true)
    @Override
    public long totalMessages(UUID userId) {
        CurrentUser current = currentUserApi.current();
        if (!current.id().equals(userId)) {
            throw new org.springframework.security.access.AccessDeniedException("只能查看自己的站内消息");
        }
        Long total =
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.ntf_message where recipient_id = ?",
                        Long.class,
                        userId);
        return total == null ? 0 : total;
    }

    @Override
    public AutoCloseable subscribe(UUID userId, Consumer<NotifyStreamEvent> consumer) {
        CopyOnWriteArrayList<Consumer<NotifyStreamEvent>> listeners =
                subscribers.computeIfAbsent(userId, ignored -> new CopyOnWriteArrayList<>());
        listeners.add(consumer);
        return () -> {
            listeners.remove(consumer);
            if (listeners.isEmpty()) {
                subscribers.remove(userId, listeners);
            }
        };
    }

    private void send(UUID userId, NotifyStreamEvent event) {
        List<Consumer<NotifyStreamEvent>> listeners = subscribers.get(userId);
        if (listeners != null) {
            listeners.forEach(listener -> listener.accept(event));
        }
    }
}

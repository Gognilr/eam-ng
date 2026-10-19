package com.plant.eam.integration.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.integration.api.IntegrationMessage;
import com.plant.eam.integration.api.IntegrationOutboxView;
import com.plant.eam.integration.domain.IntegrationErrors;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
class IntegrationOutboxStore {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final IntegrationJsonRedactor redactor;
    private final Ids ids;
    private final Clock clock;

    IntegrationOutboxStore(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            IntegrationJsonRedactor redactor,
            Ids ids,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.redactor = redactor;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    UUID enqueue(
            String integrationCode,
            String messageType,
            String businessKey,
            JsonNode payload,
            String docType,
            UUID docId,
            UUID operatorId) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID id = ids.newId();
        jdbcTemplate.update(
                "insert into sys.itg_outbox (id, integration_code, message_type, business_key, payload, doc_type, doc_id, status, attempts, next_attempt_at, created_at, created_by, updated_at, updated_by, version) values (?, ?, ?, ?, ?::jsonb, ?, ?, 'PENDING', 0, ?, ?, ?, ?, ?, 0)",
                id,
                integrationCode,
                messageType,
                businessKey,
                write(payload),
                docType,
                docId,
                now,
                now,
                operatorId,
                now,
                operatorId);
        return id;
    }

    @Transactional
    List<ClaimedMessage> claimNext() {
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<Candidate> candidates =
                jdbcTemplate.query(
                        "select o.id, o.integration_code, o.message_type, o.business_key, o.payload::text as payload, o.doc_type, o.doc_id, o.attempts, o.created_at, o.version, o.status from sys.itg_outbox o join sys.itg_config c on c.code = o.integration_code where o.status in ('PENDING', 'FAILED') and o.next_attempt_at <= ? and c.enabled = true and c.status <> 'DOWN' and not exists (select 1 from sys.itg_outbox earlier where earlier.integration_code = o.integration_code and earlier.business_key = o.business_key and (earlier.created_at, earlier.id) < (o.created_at, o.id) and earlier.status not in ('SENT', 'ABANDONED')) order by o.created_at, o.id limit 1 for update of o skip locked",
                        (rs, rowNum) ->
                                new Candidate(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("integration_code"),
                                        rs.getString("message_type"),
                                        rs.getString("business_key"),
                                        read(rs.getString("payload")),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class),
                                        rs.getInt("attempts"),
                                        rs.getObject("created_at", OffsetDateTime.class),
                                        rs.getInt("version"),
                                        rs.getString("status")),
                        now);
        if (candidates.isEmpty()) {
            return List.of();
        }
        Candidate candidate = candidates.getFirst();
        int changed =
                jdbcTemplate.update(
                        "update sys.itg_outbox set status = 'SENDING', attempts = attempts + 1, updated_at = ?, version = version + 1 where id = ? and version = ? and status in ('PENDING', 'FAILED')",
                        now,
                        candidate.id(),
                        candidate.version());
        if (changed != 1) {
            return List.of();
        }
        IntegrationMessage message =
                new IntegrationMessage(
                        candidate.id(),
                        candidate.integrationCode(),
                        candidate.messageType(),
                        candidate.businessKey(),
                        candidate.payload(),
                        candidate.docType(),
                        candidate.docId(),
                        candidate.attempts() + 1,
                        candidate.createdAt());
        return List.of(new ClaimedMessage(message, candidate.version() + 1));
    }

    @Transactional
    int recoverExpired(OffsetDateTime expiredBefore, List<Integer> retryIntervals) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<Lease> expired =
                jdbcTemplate.query(
                        "select id, integration_code, attempts, version from sys.itg_outbox where status = 'SENDING' and updated_at < ? order by updated_at, id for update skip locked",
                        (rs, rowNum) ->
                                new Lease(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("integration_code"),
                                        rs.getInt("attempts"),
                                        rs.getInt("version")),
                        expiredBefore);
        int recovered = 0;
        for (Lease lease : expired) {
            boolean dead = lease.attempts() > retryIntervals.size();
            OffsetDateTime nextAttemptAt =
                    dead ? now : now.plusMinutes(retryIntervals.get(lease.attempts() - 1));
            recovered +=
                    jdbcTemplate.update(
                            "update sys.itg_outbox set status = ?, next_attempt_at = ?, last_error = ?, updated_at = ?, version = version + 1 where id = ? and status = 'SENDING' and version = ?",
                            dead ? "DEAD" : "FAILED",
                            nextAttemptAt,
                            "投递租约到期，等待使用相同消息编号恢复",
                            now,
                            lease.id(),
                            lease.version());
        }
        return recovered;
    }

    @Transactional
    void markSent(ClaimedMessage claimed) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        int changed =
                jdbcTemplate.update(
                        "update sys.itg_outbox set status = 'SENT', sent_at = ?, last_error = null, updated_at = ?, version = version + 1 where id = ? and status = 'SENDING' and version = ?",
                        now,
                        now,
                        claimed.message().id(),
                        claimed.version());
        requireClaimChange(changed);
    }

    @Transactional
    void releaseClaim(ClaimedMessage claimed) {
        int changed =
                jdbcTemplate.update(
                        "update sys.itg_outbox set status = 'PENDING', attempts = greatest(attempts - 1, 0), updated_at = ?, version = version + 1 where id = ? and status = 'SENDING' and version = ?",
                        OffsetDateTime.now(clock),
                        claimed.message().id(),
                        claimed.version());
        requireClaimChange(changed);
    }

    @Transactional
    void markFailed(
            ClaimedMessage claimed, String status, OffsetDateTime nextAttemptAt, String safeError) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        int changed =
                jdbcTemplate.update(
                        "update sys.itg_outbox set status = ?, next_attempt_at = ?, last_error = ?, updated_at = ?, version = version + 1 where id = ? and status = 'SENDING' and version = ?",
                        status,
                        nextAttemptAt,
                        safeError,
                        now,
                        claimed.message().id(),
                        claimed.version());
        requireClaimChange(changed);
    }

    @Transactional(readOnly = true)
    List<IntegrationOutboxView> list(String status) {
        return jdbcTemplate.query(
                "select id, integration_code, message_type, business_key, payload::text as payload, doc_type, doc_id, status, attempts, next_attempt_at, last_error, sent_at, version from sys.itg_outbox where (?::varchar is null or status = ?) order by created_at desc, id desc limit 1000",
                (rs, rowNum) ->
                        new IntegrationOutboxView(
                                rs.getObject("id", UUID.class),
                                rs.getString("integration_code"),
                                rs.getString("message_type"),
                                rs.getString("business_key"),
                                redactor.redact(read(rs.getString("payload"))),
                                rs.getString("doc_type"),
                                rs.getObject("doc_id", UUID.class),
                                rs.getString("status"),
                                rs.getInt("attempts"),
                                rs.getObject("next_attempt_at", OffsetDateTime.class),
                                rs.getString("last_error"),
                                rs.getObject("sent_at", OffsetDateTime.class),
                                rs.getInt("version")),
                status,
                status);
    }

    @Transactional
    void retry(UUID id, int version, JsonNode replacementPayload, UUID operatorId) {
        OutboxState state = requireState(id);
        if (!"DEAD".equals(state.status())) {
            throw new BizException(IntegrationErrors.OUTBOX_STATE_CONFLICT);
        }
        if (state.version() != version) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        String updateSql =
                replacementPayload == null
                        ? "update sys.itg_outbox set status = 'PENDING', attempts = 0, next_attempt_at = ?, last_error = null, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status = 'DEAD'"
                        : "update sys.itg_outbox set status = 'PENDING', attempts = 0, payload = ?::jsonb, next_attempt_at = ?, last_error = null, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status = 'DEAD'";
        int changed =
                replacementPayload == null
                        ? jdbcTemplate.update(updateSql, now, now, operatorId, id, version)
                        : jdbcTemplate.update(
                                updateSql,
                                write(replacementPayload),
                                now,
                                now,
                                operatorId,
                                id,
                                version);
        if (changed != 1) {
            throw new BizException(IntegrationErrors.OUTBOX_STATE_CONFLICT);
        }
    }

    @Transactional
    void abandon(UUID id, int version, UUID operatorId) {
        OutboxState state = requireState(id);
        if (!List.of("PENDING", "FAILED", "DEAD").contains(state.status())) {
            throw new BizException(IntegrationErrors.OUTBOX_STATE_CONFLICT);
        }
        if (state.version() != version) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        int changed =
                jdbcTemplate.update(
                        "update sys.itg_outbox set status = 'ABANDONED', updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status in ('PENDING', 'FAILED', 'DEAD')",
                        OffsetDateTime.now(clock),
                        operatorId,
                        id,
                        version);
        if (changed != 1) {
            throw new BizException(IntegrationErrors.OUTBOX_STATE_CONFLICT);
        }
    }

    private OutboxState requireState(UUID id) {
        return jdbcTemplate.query(
                "select status, version from sys.itg_outbox where id = ?",
                rs -> {
                    if (!rs.next()) {
                        throw new BizException(IntegrationErrors.OUTBOX_MESSAGE_NOT_FOUND);
                    }
                    return new OutboxState(rs.getString("status"), rs.getInt("version"));
                },
                id);
    }

    private JsonNode read(String value) {
        try {
            return objectMapper.readTree(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("发件箱载荷格式无效", exception);
        }
    }

    private String write(JsonNode value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
        }
    }

    private static void requireClaimChange(int changed) {
        if (changed != 1) {
            throw new BizException(IntegrationErrors.OUTBOX_STATE_CONFLICT);
        }
    }

    record ClaimedMessage(IntegrationMessage message, int version) {}

    private record Candidate(
            UUID id,
            String integrationCode,
            String messageType,
            String businessKey,
            JsonNode payload,
            String docType,
            UUID docId,
            int attempts,
            OffsetDateTime createdAt,
            int version,
            String status) {}

    private record Lease(UUID id, String integrationCode, int attempts, int version) {}

    private record OutboxState(String status, int version) {}
}

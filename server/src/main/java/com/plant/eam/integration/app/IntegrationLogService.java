package com.plant.eam.integration.app;

import com.plant.eam.common.Ids;
import com.plant.eam.integration.api.IntegrationLogView;
import java.time.Clock;
import java.time.Duration;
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
public class IntegrationLogService {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final IntegrationJsonRedactor redactor;
    private final Ids ids;
    private final Clock clock;

    IntegrationLogService(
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
    void record(
            String integrationCode,
            String direction,
            String operation,
            UUID outboxId,
            JsonNode requestSummary,
            JsonNode responseSummary,
            Integer httpStatus,
            Duration duration,
            boolean success,
            String error) {
        OffsetDateTime loggedAt = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.itg_log (id, logged_at, integration_code, direction, operation, outbox_id, request_summary, response_summary, http_status, duration_ms, success, error) values (?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?)",
                ids.newId(),
                loggedAt,
                integrationCode,
                direction,
                operation,
                outboxId,
                write(redactor.redact(requestSummary)),
                write(redactor.redact(responseSummary)),
                httpStatus,
                duration == null ? null : Math.toIntExact(duration.toMillis()),
                success,
                error);
    }

    @Transactional(readOnly = true)
    public List<IntegrationLogView> list(String integrationCode) {
        return jdbcTemplate.query(
                "select id, logged_at, integration_code, direction, operation, outbox_id, request_summary::text as request_summary, response_summary::text as response_summary, http_status, duration_ms, success, error from sys.itg_log where (?::varchar is null or integration_code = ?) order by logged_at desc, id desc limit 1000",
                (rs, rowNum) ->
                        new IntegrationLogView(
                                rs.getObject("id", UUID.class),
                                rs.getObject("logged_at", OffsetDateTime.class),
                                rs.getString("integration_code"),
                                rs.getString("direction"),
                                rs.getString("operation"),
                                rs.getObject("outbox_id", UUID.class),
                                read(rs.getString("request_summary")),
                                read(rs.getString("response_summary")),
                                (Integer) rs.getObject("http_status"),
                                (Integer) rs.getObject("duration_ms"),
                                rs.getBoolean("success"),
                                rs.getString("error")),
                integrationCode,
                integrationCode);
    }

    private String write(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("集成日志摘要无法序列化", exception);
        }
    }

    private JsonNode read(String value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.readTree(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("集成日志摘要格式无效", exception);
        }
    }
}

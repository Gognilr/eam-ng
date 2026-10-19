package com.plant.eam.integration.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.integration.api.IntegrationReconRunView;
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
class IntegrationReconciliationStore {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Ids ids;
    private final Clock clock;

    IntegrationReconciliationStore(
            JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, Ids ids, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    UUID record(String code, OffsetDateTime runAt, String status, int diffCount, JsonNode diffs) {
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.itg_recon_run (id, integration_code, run_at, status, diff_count, diffs, created_at, updated_at, version) values (?, ?, ?, ?, ?, ?::jsonb, ?, ?, 0)",
                id,
                code,
                runAt,
                status,
                diffCount,
                write(diffs),
                now,
                now);
        return id;
    }

    @Transactional(readOnly = true)
    List<IntegrationReconRunView> list() {
        return jdbcTemplate.query(
                "select id, integration_code, run_at, status, diff_count, diffs::text as diffs, resolved_at, resolved_by, version from sys.itg_recon_run order by run_at desc, id desc limit 1000",
                (rs, rowNum) ->
                        new IntegrationReconRunView(
                                rs.getObject("id", UUID.class),
                                rs.getString("integration_code"),
                                rs.getObject("run_at", OffsetDateTime.class),
                                rs.getString("status"),
                                rs.getInt("diff_count"),
                                read(rs.getString("diffs")),
                                rs.getObject("resolved_at", OffsetDateTime.class),
                                rs.getObject("resolved_by", UUID.class),
                                rs.getInt("version")));
    }

    @Transactional
    void resolve(UUID id, int version, UUID operatorId) {
        RunState state =
                jdbcTemplate.query(
                        "select status, resolved_at, version from sys.itg_recon_run where id = ?",
                        rs -> {
                            if (!rs.next()) {
                                throw new BizException(IntegrationErrors.RECON_RUN_NOT_FOUND);
                            }
                            return new RunState(
                                    rs.getString("status"),
                                    rs.getObject("resolved_at", OffsetDateTime.class),
                                    rs.getInt("version"));
                        },
                        id);
        if (!"DIFF".equals(state.status()) || state.resolvedAt() != null) {
            throw new BizException(IntegrationErrors.RECON_RUN_STATE_CONFLICT);
        }
        if (state.version() != version) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        int changed =
                jdbcTemplate.update(
                        "update sys.itg_recon_run set resolved_at = ?, resolved_by = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status = 'DIFF' and resolved_at is null",
                        OffsetDateTime.now(clock),
                        operatorId,
                        OffsetDateTime.now(clock),
                        operatorId,
                        id,
                        version);
        if (changed != 1) {
            throw new BizException(IntegrationErrors.RECON_RUN_STATE_CONFLICT);
        }
    }

    private String write(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("集成对账差异无法序列化", exception);
        }
    }

    private JsonNode read(String value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.readTree(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("集成对账差异格式无效", exception);
        }
    }

    private record RunState(String status, OffsetDateTime resolvedAt, int version) {}
}

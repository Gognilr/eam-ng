package com.plant.eam.audit.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditChainResult;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.audit.api.AuditVerificationApi;
import com.plant.eam.common.Ids;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class AuditHashService implements AuditApi, AuditVerificationApi {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Ids ids;
    private final Clock clock;

    public AuditHashService(
            JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, Ids ids, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public UUID log(AuditCommand command) {
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.aud_log (id, logged_at, category, action, module_code, doc_type, doc_id, operator_id, operator_name, summary, detail) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)",
                id,
                now,
                command.category(),
                command.action(),
                command.moduleCode(),
                command.docType(),
                command.docId(),
                command.operatorId(),
                command.operatorName(),
                command.summary(),
                writeJson(command.detail()));
        return id;
    }

    @Transactional
    public int sealPending() {
        Boolean locked =
                jdbcTemplate.queryForObject(
                        "select pg_try_advisory_xact_lock(62492011, 17)", Boolean.class);
        if (!Boolean.TRUE.equals(locked)) {
            return 0;
        }
        List<AuditRow> rows =
                jdbcTemplate.query(
                        "select id, logged_at, category, action, module_code, doc_type, doc_id, operator_id, operator_name, summary, detail::text from sys.aud_log where sealed_at is null order by logged_at, id for update",
                        (rs, rowNum) ->
                                new AuditRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("logged_at", OffsetDateTime.class),
                                        rs.getString("category"),
                                        rs.getString("action"),
                                        rs.getString("module_code"),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class),
                                        rs.getObject("operator_id", UUID.class),
                                        rs.getString("operator_name"),
                                        rs.getString("summary"),
                                        rs.getString("detail")));
        String previousHash =
                jdbcTemplate
                        .query(
                                "select hash from sys.aud_log where hash is not null order by logged_at desc, id desc limit 1",
                                (rs, rowNum) -> rs.getString(1))
                        .stream()
                        .findFirst()
                        .orElse(null);
        OffsetDateTime sealedAt = OffsetDateTime.now(clock);
        for (AuditRow row : rows) {
            String hash = hash(previousHash, row);
            jdbcTemplate.update(
                    "update sys.aud_log set prev_hash = ?, hash = ?, sealed_at = ? where id = ? and logged_at = ? and sealed_at is null",
                    previousHash,
                    hash,
                    sealedAt,
                    row.id(),
                    row.loggedAt());
            previousHash = hash;
        }
        writeClosedDayDigests();
        return rows.size();
    }

    @Override
    @Transactional(readOnly = true)
    public AuditChainResult verifyAll() {
        List<AuditRow> rows =
                jdbcTemplate.query(
                        "select id, logged_at, category, action, module_code, doc_type, doc_id, operator_id, operator_name, summary, detail::text, prev_hash, hash from sys.aud_log order by logged_at, id",
                        (rs, rowNum) ->
                                new AuditRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("logged_at", OffsetDateTime.class),
                                        rs.getString("category"),
                                        rs.getString("action"),
                                        rs.getString("module_code"),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class),
                                        rs.getObject("operator_id", UUID.class),
                                        rs.getString("operator_name"),
                                        rs.getString("summary"),
                                        rs.getString("detail"),
                                        rs.getString("prev_hash"),
                                        rs.getString("hash")));
        String previousHash = null;
        long checked = 0;
        for (AuditRow row : rows) {
            if (row.hashValue() == null
                    || !java.util.Objects.equals(previousHash, trim(row.previousHash()))) {
                return new AuditChainResult(false, checked, row.id());
            }
            String expectedHash = hash(previousHash, row);
            if (!expectedHash.equals(trim(row.hashValue()))) {
                return new AuditChainResult(false, checked, row.id());
            }
            previousHash = expectedHash;
            checked++;
        }
        return new AuditChainResult(true, checked, null);
    }

    private void writeClosedDayDigests() {
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
        List<DailyDigest> digests =
                jdbcTemplate.query(
                        "select (logged_at at time zone 'Asia/Shanghai')::date as day, count(*) as record_count, (array_agg(hash order by logged_at desc, id desc))[1] as last_hash from sys.aud_log where sealed_at is not null and (logged_at at time zone 'Asia/Shanghai')::date < ? group by day",
                        (rs, rowNum) ->
                                new DailyDigest(
                                        rs.getObject("day", LocalDate.class),
                                        rs.getInt("record_count"),
                                        rs.getString("last_hash")),
                        today);
        for (DailyDigest digest : digests) {
            jdbcTemplate.update(
                    "insert into sys.aud_digest (day, record_count, last_hash, created_at) values (?, ?, ?, ?) on conflict (day) do update set record_count = excluded.record_count, last_hash = excluded.last_hash, created_at = excluded.created_at",
                    digest.day(),
                    digest.recordCount(),
                    digest.lastHash(),
                    OffsetDateTime.now(clock));
        }
    }

    private String hash(String previousHash, AuditRow row) {
        Map<String, Object> canonical = new TreeMap<>();
        canonical.put("id", row.id());
        canonical.put("loggedAt", row.loggedAt());
        canonical.put("category", row.category());
        canonical.put("action", row.action());
        canonical.put("moduleCode", row.moduleCode());
        canonical.put("docType", row.docType());
        canonical.put("docId", row.docId());
        canonical.put("operatorId", row.operatorId());
        canonical.put("operatorName", row.operatorName());
        canonical.put("summary", row.summary());
        canonical.put("detail", readJson(row.detail()));
        byte[] body =
                ((previousHash == null ? "" : previousHash) + writeJson(canonical))
                        .getBytes(StandardCharsets.UTF_8);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK 不支持 SHA-256", exception);
        }
    }

    private Object readJson(String value) {
        if (value == null) {
            return null;
        }
        try {
            JsonNode parsed = objectMapper.readTree(value);
            return canonicalize(parsed);
        } catch (Exception exception) {
            throw new IllegalStateException("审计明细不是有效 JSON", exception);
        }
    }

    private Object canonicalize(JsonNode node) {
        if (node.isObject()) {
            Map<String, Object> sorted = new TreeMap<>();
            node.properties()
                    .forEach(entry -> sorted.put(entry.getKey(), canonicalize(entry.getValue())));
            return sorted;
        }
        if (node.isArray()) {
            List<Object> values = new ArrayList<>();
            node.forEach(item -> values.add(canonicalize(item)));
            return values;
        }
        return node;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new IllegalStateException("审计明细无法序列化", exception);
        }
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
    }

    private record AuditRow(
            UUID id,
            OffsetDateTime loggedAt,
            String category,
            String action,
            String moduleCode,
            String docType,
            UUID docId,
            UUID operatorId,
            String operatorName,
            String summary,
            String detail,
            String previousHash,
            String hashValue) {
        AuditRow(
                UUID id,
                OffsetDateTime loggedAt,
                String category,
                String action,
                String moduleCode,
                String docType,
                UUID docId,
                UUID operatorId,
                String operatorName,
                String summary,
                String detail) {
            this(
                    id,
                    loggedAt,
                    category,
                    action,
                    moduleCode,
                    docType,
                    docId,
                    operatorId,
                    operatorName,
                    summary,
                    detail,
                    null,
                    null);
        }
    }

    private record DailyDigest(LocalDate day, int recordCount, String lastHash) {}
}

package com.plant.eam.audit.app;

import com.plant.eam.audit.api.AuditDigestView;
import com.plant.eam.audit.api.AuditLogFilter;
import com.plant.eam.audit.api.AuditLogView;
import com.plant.eam.common.PageQuery;
import com.plant.eam.common.PageResult;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class AuditQueryService {
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper json;

    public AuditQueryService(NamedParameterJdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public PageResult<AuditLogView> logs(AuditLogFilter filter, PageQuery page) {
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("from", filter.from());
        parameters.put("to", filter.to());
        parameters.put("category", filter.category());
        parameters.put("module", filter.moduleCode());
        parameters.put("action", filter.action());
        parameters.put("docType", filter.docType());
        parameters.put("docId", filter.docId());
        parameters.put("operator", filter.operatorId());
        parameters.put("limit", page.size());
        parameters.put("offset", (long) (page.page() - 1) * page.size());
        long total =
                jdbc.queryForObject(
                        "select count(*) from sys.aud_log where (:from::timestamptz is null or logged_at >= :from) and (:to::timestamptz is null or logged_at < :to) and (:category::text is null or category = :category) and (:module::text is null or module_code = :module) and (:action::text is null or action = :action) and (:docType::text is null or doc_type = :docType) and (:docId::uuid is null or doc_id = :docId) and (:operator::uuid is null or operator_id = :operator)",
                        parameters,
                        Long.class);
        var items =
                jdbc.query(
                        "select * from sys.aud_log where (:from::timestamptz is null or logged_at >= :from) and (:to::timestamptz is null or logged_at < :to) and (:category::text is null or category = :category) and (:module::text is null or module_code = :module) and (:action::text is null or action = :action) and (:docType::text is null or doc_type = :docType) and (:docId::uuid is null or doc_id = :docId) and (:operator::uuid is null or operator_id = :operator) order by logged_at desc, id desc limit :limit offset :offset",
                        parameters,
                        (rs, n) ->
                                new AuditLogView(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("logged_at", OffsetDateTime.class),
                                        rs.getString("category"),
                                        rs.getString("action"),
                                        rs.getString("module_code"),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class),
                                        rs.getObject("operator_id", UUID.class),
                                        rs.getString("operator_name"),
                                        rs.getObject("device_id", UUID.class),
                                        rs.getString("ip"),
                                        rs.getString("summary"),
                                        rs.getString("detail") == null
                                                ? null
                                                : json.readTree(rs.getString("detail")),
                                        rs.getString("prev_hash"),
                                        rs.getString("hash"),
                                        rs.getObject("sealed_at", OffsetDateTime.class),
                                        rs.getInt("hash_version")));
        return new PageResult<>(items, total, page.page(), page.size());
    }

    @Transactional(readOnly = true)
    public PageResult<AuditDigestView> digests(LocalDate from, LocalDate to, PageQuery page) {
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("from", from);
        parameters.put("to", to);
        parameters.put("limit", page.size());
        parameters.put("offset", (long) (page.page() - 1) * page.size());
        long total =
                jdbc.queryForObject(
                        "select count(*) from sys.aud_digest where (:from::date is null or day >= :from) and (:to::date is null or day < :to)",
                        parameters,
                        Long.class);
        var items =
                jdbc.query(
                        "select * from sys.aud_digest where (:from::date is null or day >= :from) and (:to::date is null or day < :to) order by day desc limit :limit offset :offset",
                        parameters,
                        (rs, n) ->
                                new AuditDigestView(
                                        rs.getObject("day", LocalDate.class),
                                        rs.getInt("record_count"),
                                        rs.getString("last_hash"),
                                        rs.getObject("created_at", OffsetDateTime.class)));
        return new PageResult<>(items, total, page.page(), page.size());
    }
}

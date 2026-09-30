package com.plant.eam.audit.app;

import com.plant.eam.audit.api.*;
import com.plant.eam.audit.domain.AuditErrors;
import com.plant.eam.audit.spi.*;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class ChangeHistoryService implements ChangeHistoryApi {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final Ids ids;
    private final SignatureIdentityPort identity;
    private final SignatureScopePort scope;

    public ChangeHistoryService(
            JdbcTemplate jdbc,
            ObjectMapper json,
            Clock clock,
            Ids ids,
            SignatureIdentityPort identity,
            SignatureScopePort scope) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.ids = ids;
        this.identity = identity;
        this.scope = scope;
    }

    @Override
    @Transactional
    public <T> void updateTracked(
            TrackedMapper<T> mapper, UUID id, T value, String source, String reason) {
        var annotation = value.getClass().getAnnotation(TrackChanges.class);
        if (annotation == null
                || !Set.of("WEB", "APP", "IMPORT", "SYSTEM", "SYNC").contains(source))
            throw new BizException(AuditErrors.TRACKING_INVALID);
        scope.requireWrite(annotation.docType(), id);
        T previous = mapper.lock(id);
        if (previous == null) throw new BizException(AuditErrors.NOT_FOUND);
        var old = mapper.fields(previous);
        var next = mapper.fields(value);
        Set<String> sensitive = Set.of(annotation.sensitiveFields());
        List<Map<String, Object>> diff = new ArrayList<>();
        for (String field : annotation.fields()) {
            if (field.toLowerCase(Locale.ROOT)
                    .matches(".*(password|credential|token|privatekey|secretkey).*"))
                throw new BizException(AuditErrors.TRACKING_INVALID);
            if (!old.containsKey(field) || !next.containsKey(field))
                throw new BizException(AuditErrors.TRACKING_INVALID);
            if (!Objects.equals(old.get(field), next.get(field))) {
                Map<String, Object> change = new LinkedHashMap<>();
                change.put("field", field);
                change.put("old", sensitive.contains(field) ? "***" : old.get(field));
                change.put("new", sensitive.contains(field) ? "***" : next.get(field));
                diff.add(change);
            }
        }
        if (!mapper.update(id, value)) throw new BizException(AuditErrors.TRACKING_INVALID);
        if (diff.isEmpty()) return;
        var actor = identity.current();
        jdbc.update(
                "insert into sys.aud_change_log(id,entity_type,entity_id,diff,source,reason,changed_by,changed_at) values(?,?,?,?::jsonb,?,?,?,?)",
                ids.newId(),
                annotation.entityType(),
                id,
                json.writeValueAsString(diff),
                source,
                reason,
                actor.userId(),
                OffsetDateTime.now(clock));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ChangeHistoryView> history(String type, UUID id) {
        scope.requireEntityRead(type, id);
        return jdbc.query(
                "select * from sys.aud_change_log where entity_type = ? and entity_id = ? order by changed_at desc,id desc",
                (rs, n) ->
                        new ChangeHistoryView(
                                rs.getObject("id", UUID.class),
                                rs.getString("entity_type"),
                                rs.getObject("entity_id", UUID.class),
                                json.readTree(rs.getString("diff")),
                                rs.getString("source"),
                                rs.getString("reason"),
                                rs.getObject("changed_by", UUID.class),
                                rs.getObject("changed_at", OffsetDateTime.class)),
                type,
                id);
    }
}

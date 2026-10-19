package com.plant.eam.asset.app;

import com.plant.eam.attr.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-517/532：旧值只来自当前实际父/子行，不接受客户端旧数据或型号来源证明。 */
@Service
@NoDataScope(reason = "Q-532：edit及父version/WRITE锁后绑定自有父/当前子行捕获，历史类型只经attr API；事务首次源缓存不代替目标授权")
public class EquipmentReferenceSourceService {
    private final JdbcTemplate jdbc;
    private final EquipmentStatusWriteGuard guard;
    private final HistoricalReferenceValuesApi history;
    private final ObjectMapper mapper;
    private final Object transactionKey = new Object();
    // hardcode-ok: B01子表编码varchar(64)容量。
    private static final int CODE_LIMIT = 64;

    public EquipmentReferenceSourceService(
            JdbcTemplate jdbc,
            EquipmentStatusWriteGuard guard,
            HistoricalReferenceValuesApi history,
            ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.guard = guard;
        this.history = history;
        this.mapper = mapper;
    }

    public record Source(
            UUID actorId,
            UUID equipmentId,
            UUID classId,
            String scope,
            String scopeCode,
            UUID sourceRowId,
            UUID templateVersionId,
            JsonNode previousValues,
            HistoricalReferenceValues references) {
        public Source {
            previousValues = previousValues == null ? null : previousValues.deepCopy();
        }

        @Override
        public JsonNode previousValues() {
            return previousValues == null ? null : previousValues.deepCopy();
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Source field(UUID id, Integer version) {
        return capture(id, version, "FIELD", null, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Source subRow(UUID id, Integer version, String code, UUID rowId) {
        if (code == null || code.isBlank() || code.length() > CODE_LIMIT)
            throw new BizException(CommonErrors.BAD_REQUEST);
        return capture(id, version, "SUBTABLE", code, rowId);
    }

    private Source capture(UUID id, Integer version, String scope, String code, UUID rowId) {
        var locked = guard.lockForEdit(id, version);
        UUID actor = locked.actorId();
        same(actor);
        var sources = cache();
        var key = new Key(id, scope, code, rowId);
        var stored = sources.get(key);
        if (stored != null) {
            if (!actor.equals(stored.actorId())
                    || !locked.equipment().classId().equals(stored.classId()))
                throw new BizException(CommonErrors.VERSION_CONFLICT);
            return stored;
        }
        Row row;
        if ("FIELD".equals(scope)) {
            var found =
                    jdbc.query(
                            "select attrs::text as data,attr_version_id from asset.equipment where id=?",
                            (rs, n) ->
                                    new Row(
                                            rs.getString("data"),
                                            rs.getObject("attr_version_id", UUID.class)),
                            id);
            if (found.size() != 1) throw missing();
            row = found.getFirst();
        } else if (rowId == null) {
            row = new Row(null, null);
        } else {
            var found =
                    jdbc.query(
                            """
                select r.data::text as data,r.attr_version_id from asset.equipment_sub_row r
                where r.id=? and r.equipment_id=? and r.subtable_code=?
                  and r.revision_id is not distinct from (
                    select h.id from asset.equipment_sub_revision h
                    where h.equipment_id=r.equipment_id and h.subtable_code=r.subtable_code
                    order by h.revision_no desc limit 1)
                for share of r
                """,
                            (rs, n) ->
                                    new Row(
                                            rs.getString("data"),
                                            rs.getObject("attr_version_id", UUID.class)),
                            rowId,
                            id,
                            code);
            if (found.size() != 1) throw missing();
            row = found.getFirst();
        }
        same(actor);
        var previous = row.data() == null ? null : mapper.readTree(row.data());
        var typed =
                row.version() == null
                        ? new HistoricalReferenceValues(null, scope, code, Map.of())
                        : history.describe(row.version(), scope, code, previous);
        same(actor);
        if (typed == null
                || !Objects.equals(row.version(), typed.versionId())
                || !scope.equals(typed.scope())
                || !Objects.equals(code, typed.scopeCode()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        var after = guard.lockForEdit(id, version);
        if (!actor.equals(after.actorId()) || !locked.equipment().equals(after.equipment()))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        same(actor);
        var result =
                new Source(
                        actor,
                        id,
                        locked.equipment().classId(),
                        scope,
                        code,
                        rowId,
                        row.version(),
                        previous,
                        typed);
        sources.put(key, result);
        return result;
    }

    @SuppressWarnings("unchecked")
    private Map<Key, Source> cache() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw new BizException(CommonErrors.ACCESS_DENIED);
        var old = TransactionSynchronizationManager.getResource(transactionKey);
        if (old != null) return (Map<Key, Source>) old;
        var result = new HashMap<Key, Source>();
        TransactionSynchronizationManager.bindResource(transactionKey, result);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void suspend() {
                        TransactionSynchronizationManager.unbindResource(transactionKey);
                    }

                    @Override
                    public void resume() {
                        TransactionSynchronizationManager.bindResource(transactionKey, result);
                    }

                    @Override
                    public void afterCompletion(int status) {
                        TransactionSynchronizationManager.unbindResourceIfPossible(transactionKey);
                    }
                });
        return result;
    }

    private void same(UUID actor) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || !actor.equals(user.userId())) throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private record Key(UUID equipmentId, String scope, String code, UUID rowId) {}

    private record Row(String data, UUID version) {}
}

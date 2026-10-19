package com.plant.eam.attr.app;

import com.plant.eam.attr.api.*;
import com.plant.eam.attr.domain.AttrErrors;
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

@Service
@NoDataScope(reason = "Q-532：可信实际写事务只解析attr自有历史定义，业务对象WRITE及服务器原值由拥有模块核验，不返回其他业务表数据")
public class HistoricalReferenceValuesService implements HistoricalReferenceValuesApi {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public HistoricalReferenceValuesService(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public HistoricalReferenceValues describe(UUID id, String scope, String code, JsonNode values) {
        UUID actor = actor();
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
        if (id == null
                || scope == null
                || !Set.of("FIELD", "SUBTABLE", "RECORD").contains(scope)
                || ("FIELD".equals(scope) ? code != null : code == null || code.isBlank())
                || (values != null && !values.isObject()))
            throw new BizException(CommonErrors.BAD_REQUEST);
        var definitions =
                jdbc.queryForList(
                        "select v.definition::text from sys.attr_template_version v join sys.attr_template t on t.id=v.template_id where v.id=? and t.target_kind='EQUIP_CLASS' for share of v,t",
                        String.class,
                        id);
        same(actor);
        if (definitions.size() != 1) throw changed();
        var definition = mapper.readTree(definitions.getFirst());
        if (!definition.isObject()) throw changed();
        JsonNode fields = definition.get("fields");
        if (!"FIELD".equals(scope)) {
            fields = null;
            boolean found = false;
            for (var partition :
                    definition.path("SUBTABLE".equals(scope) ? "subtables" : "recordTypes")) {
                if (code.equals(partition.path("code").asString())) {
                    if (found) throw denied();
                    found = true;
                    fields = partition.get("fields");
                }
            }
        }
        var result = new TreeMap<String, Map<String, JsonNode>>();
        if (fields != null) {
            if (!fields.isArray()) throw denied();
            var seen = new HashSet<String>();
            for (var field : fields) {
                String fieldCode = field.path("code").asString(),
                        type = field.path("type").asString();
                if (fieldCode == null
                        || fieldCode.isBlank()
                        || type == null
                        || type.isBlank()
                        || !seen.add(fieldCode)) throw denied();
                var value = values == null ? null : values.get(fieldCode);
                if ((type.startsWith("REF_") || "FILE".equals(type))
                        && value != null
                        && !value.isNull()
                        && !(value.isArray() && value.isEmpty()))
                    result.computeIfAbsent(type, key -> new TreeMap<>())
                            .put(fieldCode, value.deepCopy());
            }
        }
        same(actor);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw denied();
                        same(actor);
                        var current =
                                jdbc.queryForList(
                                        "select v.definition::text from sys.attr_template_version v join sys.attr_template t on t.id=v.template_id where v.id=? and t.target_kind='EQUIP_CLASS'",
                                        String.class,
                                        id);
                        if (current.size() != 1
                                || !definition.equals(mapper.readTree(current.getFirst())))
                            throw changed();
                        same(actor);
                    }
                });
        return new HistoricalReferenceValues(id, scope, code, result);
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || user.userId() == null)
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return user.userId();
    }

    private void same(UUID expected) {
        if (!expected.equals(actor())) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException changed() {
        return new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
    }
}

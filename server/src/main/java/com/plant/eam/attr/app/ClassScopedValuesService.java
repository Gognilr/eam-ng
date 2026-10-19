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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-519：可信身份/已有写事务，只锁attr自有当前模板与版本；业务对象WRITE及引用授权由归属保存模块负责")
public class ClassScopedValuesService implements ClassScopedValuesApi {
    private final JdbcTemplate jdbc;
    private final AttrTemplateApi templates;
    private final ObjectMapper mapper;

    public ClassScopedValuesService(
            JdbcTemplate jdbc, AttrTemplateApi templates, ObjectMapper mapper) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.templates = Objects.requireNonNull(templates);
        this.mapper = Objects.requireNonNull(mapper);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    @Override
    public ClassScopedValuesResult validate(
            UUID classId, UUID expectedVersionId, String scope, String scopeCode, JsonNode values) {
        UUID actor = actor();
        var candidate = lock(actor, classId, expectedVersionId, scope, scopeCode);
        var input = values == null ? null : values.deepCopy();
        // 规格：P3 2.3，新增必填也约束修改后的完整数据；不使用型号的部分默认值模式。
        var validation = templates.validateScope(expectedVersionId, scope, scopeCode, input, false);
        same(actor);
        if (validation == null || validation.valid() != validation.errors().isEmpty())
            throw denied();
        if (!validation.valid()) {
            current(actor, classId, candidate);
            return new ClassScopedValuesResult(expectedVersionId, validation, null, Map.of());
        }
        var normalized = templates.normalizeScope(expectedVersionId, scope, scopeCode, input);
        same(actor);
        if (normalized == null || !normalized.isObject()) throw denied();
        var references = references(candidate.definition(), scope, scopeCode, normalized);
        current(actor, classId, candidate);
        return new ClassScopedValuesResult(expectedVersionId, validation, normalized, references);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public TemplateVersionRef requireFields(UUID classId, UUID expectedVersionId) {
        var row = lock(actor(), classId, expectedVersionId, "FIELD", null);
        if (!row.definition().path("fields").isArray()) throw changed();
        return row;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public TemplateVersionRef requireSubtable(UUID classId, UUID expectedVersionId, String code) {
        return requirePartition(classId, expectedVersionId, "SUBTABLE", code);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public TemplateVersionRef requireRecord(UUID classId, UUID expectedVersionId, String code) {
        return requirePartition(classId, expectedVersionId, "RECORD", code);
    }

    private TemplateVersionRef requirePartition(
            UUID classId, UUID expectedVersionId, String scope, String code) {
        UUID actor = actor();
        var candidate = lock(actor, classId, expectedVersionId, scope, code);
        int found = 0;
        for (var table :
                candidate
                        .definition()
                        .path("SUBTABLE".equals(scope) ? "subtables" : "recordTypes")) {
            if (code.equals(table.path("code").asString())) {
                if (!table.path("fields").isArray()) throw changed();
                found++;
            }
        }
        if (found != 1) throw changed();
        current(actor, classId, candidate);
        return candidate;
    }

    private TemplateVersionRef lock(
            UUID actor, UUID classId, UUID expectedVersionId, String scope, String scopeCode) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
        if (classId == null
                || expectedVersionId == null
                || scope == null
                || !Set.of("FIELD", "SUBTABLE", "RECORD").contains(scope)
                || ("FIELD".equals(scope)
                        ? scopeCode != null
                        : scopeCode == null || scopeCode.isBlank()))
            throw new BizException(CommonErrors.BAD_REQUEST);
        var candidate = resolve(actor, classId);
        if (!expectedVersionId.equals(candidate.versionId())) throw changed();
        var rows =
                jdbc.query(
                        """
                select t.id as template_id,t.current_version_id,t.target_kind,t.target_ref,t.enabled,
                    v.version_no,v.status,v.definition::text as definition
                from sys.attr_template t join sys.attr_template_version v
                    on v.id=t.current_version_id and v.template_id=t.id
                where t.id=? and v.id=? for share of t,v
                """,
                        (rs, n) ->
                                new Locked(
                                        rs.getObject("template_id", UUID.class),
                                        rs.getObject("current_version_id", UUID.class),
                                        rs.getString("target_kind"),
                                        rs.getString("target_ref"),
                                        rs.getBoolean("enabled"),
                                        rs.getInt("version_no"),
                                        rs.getString("status"),
                                        mapper.readTree(rs.getString("definition"))),
                        candidate.templateId(),
                        expectedVersionId);
        same(actor);
        if (rows.size() != 1) throw changed();
        var locked = rows.getFirst();
        if (!locked.enabled()
                || !"PUBLISHED".equals(locked.status())
                || !"EQUIP_CLASS".equals(locked.kind())
                || !candidate.templateId().equals(locked.templateId())
                || !expectedVersionId.equals(locked.versionId())
                || candidate.versionNo() != locked.versionNo()
                || !Objects.equals(candidate.targetRef(), locked.ref())
                || (locked.ref() != null && !classId.toString().equals(locked.ref()))
                || locked.definition() == null
                || !locked.definition().isObject()
                || !locked.definition().equals(candidate.definition())) throw changed();
        current(actor, classId, candidate);
        return candidate;
    }

    private Map<String, Map<String, JsonNode>> references(
            JsonNode definition, String scope, String code, JsonNode values) {
        JsonNode fields = definition.path("fields");
        if (!"FIELD".equals(scope)) {
            fields = null;
            for (var container :
                    definition.path("SUBTABLE".equals(scope) ? "subtables" : "recordTypes"))
                if (code.equals(container.path("code").asString())) {
                    fields = container.path("fields");
                    break;
                }
            if (fields == null) throw changed();
        }
        var result = new TreeMap<String, Map<String, JsonNode>>();
        for (var field : fields) {
            String type = field.path("type").asString(), fieldCode = field.path("code").asString();
            var value = values.get(fieldCode);
            if ((type.startsWith("REF_") || "FILE".equals(type))
                    && value != null
                    && !value.isNull()
                    && !(value.isArray() && value.isEmpty()))
                result.computeIfAbsent(type, key -> new TreeMap<>())
                        .put(fieldCode, value.deepCopy());
        }
        return result;
    }

    private TemplateVersionRef resolve(UUID actor, UUID classId) {
        var found = templates.templateFor("EQUIP_CLASS", classId.toString());
        same(actor);
        if (found == null) throw denied();
        var row = found.orElseThrow(this::changed);
        if (row.templateId() == null
                || row.versionId() == null
                || !"EQUIP_CLASS".equals(row.targetKind())
                || (row.targetRef() != null && !classId.toString().equals(row.targetRef()))
                || row.definition() == null
                || !row.definition().isObject()) throw denied();
        return new TemplateVersionRef(
                row.templateId(),
                row.versionId(),
                row.versionNo(),
                row.targetKind(),
                row.targetRef(),
                row.definition().deepCopy());
    }

    private void current(UUID actor, UUID classId, TemplateVersionRef expected) {
        if (!expected.equals(resolve(actor, classId))) throw changed();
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

    private record Locked(
            UUID templateId,
            UUID versionId,
            String kind,
            String ref,
            boolean enabled,
            int versionNo,
            String status,
            JsonNode definition) {}
}

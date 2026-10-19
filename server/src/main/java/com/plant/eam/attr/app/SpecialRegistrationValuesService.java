package com.plant.eam.attr.app;

import com.plant.eam.attr.api.*;
import com.plant.eam.attr.domain.AttrErrors;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-569：可信已有写事务，只锁attr自有SE_REG当前模板/版本；资产负责设备WRITE和真实REF/FILE授权")
public class SpecialRegistrationValuesService implements SpecialRegistrationValuesApi {
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public HistoricalReferenceValues describeHistorical(UUID versionId, JsonNode storedValues) {
        var actor = actor();
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
        if (versionId == null || (storedValues != null && !storedValues.isObject()))
            throw new BizException(CommonErrors.BAD_REQUEST);
        var definitions =
                jdbc.queryForList(
                        "select v.definition::text from sys.attr_template_version v join sys.attr_template t on t.id=v.template_id where v.id=? and t.target_kind='SE_REG' for share of v,t",
                        String.class,
                        versionId);
        same(actor);
        if (definitions.size() != 1) throw changed();
        var definition = mapper.readTree(definitions.getFirst());
        if (!definition.isObject()) throw changed();
        var references = new TreeMap<String, Map<String, JsonNode>>();
        var fields = definition.get("fields");
        if (fields != null) {
            if (!fields.isArray()) throw denied();
            var seen = new HashSet<String>();
            for (var field : fields) {
                String code = field.path("code").asString(), type = field.path("type").asString();
                if (code == null
                        || code.isBlank()
                        || type == null
                        || type.isBlank()
                        || !seen.add(code)) throw denied();
                var value = storedValues == null ? null : storedValues.get(code);
                if ((type.startsWith("REF_") || "FILE".equals(type))
                        && value != null
                        && !value.isNull()
                        && !(value.isArray() && value.isEmpty()))
                    references
                            .computeIfAbsent(type, key -> new TreeMap<>())
                            .put(code, value.deepCopy());
            }
        }
        same(actor);
        TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw denied();
                        same(actor);
                        var current =
                                jdbc.queryForList(
                                        "select v.definition::text from sys.attr_template_version v join sys.attr_template t on t.id=v.template_id where v.id=? and t.target_kind='SE_REG'",
                                        String.class,
                                        versionId);
                        if (current.size() != 1
                                || !definition.equals(mapper.readTree(current.getFirst())))
                            throw changed();
                        same(actor);
                    }
                });
        return new HistoricalReferenceValues(versionId, "FIELD", null, references);
    }

    private final JdbcTemplate jdbc;
    private final AttrTemplateApi templates;
    private final ObjectMapper mapper;

    public SpecialRegistrationValuesService(
            JdbcTemplate jdbc, AttrTemplateApi templates, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.templates = templates;
        this.mapper = mapper;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public TemplateVersionRef requireFields(String kindCode, UUID expectedVersionId) {
        var actor = actor();
        var result = lock(actor, kindCode, expectedVersionId);
        same(actor);
        return copy(result);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public SpecialRegistrationValuesResult validate(
            String kindCode, UUID expectedVersionId, JsonNode values) {
        var actor = actor();
        var candidate = lock(actor, kindCode, expectedVersionId);
        var input = values == null ? null : values.deepCopy();
        // 规格：P3 2.3/Q-569，校验完整字段，不套用型号部分默认值模式。
        var validation = templates.validateScope(expectedVersionId, "FIELD", null, input, false);
        same(actor);
        if (validation == null || validation.valid() != validation.errors().isEmpty())
            throw denied();
        if (!validation.valid()) {
            current(actor, kindCode, candidate);
            return new SpecialRegistrationValuesResult(
                    expectedVersionId, validation, null, Map.of());
        }
        var normalized = templates.normalizeScope(expectedVersionId, "FIELD", null, input);
        same(actor);
        if (normalized == null || !normalized.isObject()) throw denied();
        var references = new TreeMap<String, Map<String, JsonNode>>();
        for (var field : candidate.definition().path("fields")) {
            String type = field.path("type").asString(), code = field.path("code").asString();
            var value = normalized.get(code);
            if ((type.startsWith("REF_") || "FILE".equals(type))
                    && value != null
                    && !value.isNull()
                    && !(value.isArray() && value.isEmpty()))
                references
                        .computeIfAbsent(type, key -> new TreeMap<>())
                        .put(code, value.deepCopy());
        }
        current(actor, kindCode, candidate);
        return new SpecialRegistrationValuesResult(
                expectedVersionId, validation, normalized, references);
    }

    private TemplateVersionRef lock(Subject actor, String kind, UUID version) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
        if (kind == null || kind.isBlank() || version == null)
            throw new BizException(CommonErrors.BAD_REQUEST);
        var candidate = resolve(actor, kind);
        if (!version.equals(candidate.versionId())) throw changed();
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
                        version);
        same(actor);
        if (rows.size() != 1) throw changed();
        var locked = rows.getFirst();
        if (!locked.enabled()
                || !"PUBLISHED".equals(locked.status())
                || !"SE_REG".equals(locked.kind())
                || !candidate.templateId().equals(locked.templateId())
                || !version.equals(locked.versionId())
                || candidate.versionNo() != locked.versionNo()
                || !Objects.equals(candidate.targetRef(), locked.ref())
                || (locked.ref() != null && !kind.equals(locked.ref()))
                || locked.definition() == null
                || !locked.definition().isObject()
                || !locked.definition().path("fields").isArray()
                || !locked.definition().equals(candidate.definition())) throw changed();
        current(actor, kind, candidate);
        return candidate;
    }

    private TemplateVersionRef resolve(Subject actor, String kind) {
        var selected = templates.templateFor("SE_REG", kind);
        same(actor);
        if (selected == null) throw denied();
        var ref = selected.orElseThrow(this::changed);
        if (ref.templateId() == null
                || ref.versionId() == null
                || !"SE_REG".equals(ref.targetKind())
                || (ref.targetRef() != null && !kind.equals(ref.targetRef()))
                || ref.definition() == null
                || !ref.definition().isObject()) throw denied();
        return copy(ref);
    }

    private void current(Subject actor, String kind, TemplateVersionRef expected) {
        if (!expected.equals(resolve(actor, kind))) throw changed();
    }

    private TemplateVersionRef copy(TemplateVersionRef ref) {
        return new TemplateVersionRef(
                ref.templateId(),
                ref.versionId(),
                ref.versionNo(),
                ref.targetKind(),
                ref.targetRef(),
                ref.definition().deepCopy());
    }

    private Subject actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || user.userId() == null)
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return new Subject(user.userId(), auth);
    }

    private void same(Subject expected) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != expected.authentication()
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || !expected.id().equals(user.userId())) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException changed() {
        return new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
    }

    private record Subject(UUID id, Authentication authentication) {}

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

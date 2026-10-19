package com.plant.eam.attr.app;

import com.plant.eam.attr.api.*;
import com.plant.eam.attr.domain.AttrErrors;
import com.plant.eam.attr.spi.AttrClassReferenceGuard;
import com.plant.eam.attr.spi.AttrDefaultReferenceContext;
import com.plant.eam.attr.spi.AttrDefaultReferenceValidator;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-462/Q-470：归属SPI核型号写范围及有效叶分类，引用API锁适用版本；仅复用attr拥有值校验")
public class ClassTemplateDefaultsService implements ClassTemplateDefaultsApi {
    private final ClassTemplateReferenceApi references;
    private final AttrTemplateApi templates;
    private final List<AttrClassReferenceGuard> guards;
    private final List<AttrDefaultReferenceValidator> referenceValidators;
    private final ObjectMapper mapper;

    public ClassTemplateDefaultsService(
            ClassTemplateReferenceApi references,
            AttrTemplateApi templates,
            List<AttrClassReferenceGuard> guards,
            List<AttrDefaultReferenceValidator> referenceValidators,
            ObjectMapper mapper) {
        this.references = Objects.requireNonNull(references);
        this.templates = Objects.requireNonNull(templates);
        this.guards = List.copyOf(guards);
        this.referenceValidators = List.copyOf(referenceValidators);
        this.mapper = Objects.requireNonNull(mapper);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ClassTemplateDefaultsResult validate(UUID classId, UUID versionId, JsonNode input) {
        return validateModel(classId, versionId, input, null, Map.of());
    }

    ClassTemplateDefaultsResult validateModel(
            UUID classId,
            UUID versionId,
            JsonNode input,
            UUID modelId,
            Map<String, JsonNode> retained) {
        UUID actor = actor();
        if (!TransactionSynchronizationManager.isActualTransactionActive() || guards.size() != 1)
            throw denied();
        var guard = guards.getFirst();
        guard.lockWritableTarget(classId);
        same(actor);
        JsonNode values =
                input == null || input.isNull() ? mapper.createObjectNode() : input.deepCopy();
        var errors = new ArrayList<FieldValidationError>();
        TemplateVersionRef template = null;
        if (versionId != null) template = current(actor, classId, versionId);
        if (!values.isObject()) errors.add(new FieldValidationError("$", "ATTR_TYPE", "属性值必须是对象"));
        else if (versionId == null && !values.isEmpty())
            errors.add(new FieldValidationError("$", "TEMPLATE_REQUIRED", "非空型号参数必须指定适用模板版本"));
        else if (template != null) {
            // 规格：Q-462允许省略顶层必填项，已填字段仍使用P3现有严格值校验；不调用normalize丢弃键。
            checkDeclaredValues(template.definition(), values, errors);
            var validation = templates.validate(versionId, values.deepCopy(), true);
            same(actor);
            if (validation == null || validation.valid() != validation.errors().isEmpty())
                throw denied();
            errors.addAll(validation.errors());
            if (errors.isEmpty())
                checkReferences(
                        actor,
                        classId,
                        versionId,
                        template.definition(),
                        values,
                        modelId,
                        retained,
                        errors);
        }
        if (template != null) {
            var after = current(actor, classId, versionId);
            if (!template.templateId().equals(after.templateId())
                    || !template.definition().equals(after.definition()))
                throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
        }
        guard.lockWritableTarget(classId);
        same(actor);
        var validation = new ValidationResult(errors.isEmpty(), errors);
        return new ClassTemplateDefaultsResult(
                versionId, validation.valid() ? values : null, validation);
    }

    private TemplateVersionRef current(UUID actor, UUID classId, UUID versionId) {
        var ref = references.requireCurrent(classId, versionId);
        same(actor);
        if (ref == null
                || ref.templateId() == null
                || !versionId.equals(ref.versionId())
                || !"EQUIP_CLASS".equals(ref.targetKind())
                || (ref.targetRef() != null
                        && !Objects.equals(
                                classId == null ? null : classId.toString(), ref.targetRef()))
                || ref.definition() == null
                || !ref.definition().isObject()) throw denied();
        return new TemplateVersionRef(
                ref.templateId(),
                ref.versionId(),
                ref.versionNo(),
                ref.targetKind(),
                ref.targetRef(),
                ref.definition().deepCopy());
    }

    private void checkDeclaredValues(
            JsonNode definition, JsonNode values, List<FieldValidationError> errors) {
        Map<String, JsonNode> fields = new HashMap<>();
        for (JsonNode field : definition.path("fields"))
            fields.put(field.path("code").asString(), field);
        for (String key : values.propertyNames()) {
            var field = fields.get(key);
            if (field == null) {
                errors.add(new FieldValidationError(key, "UNKNOWN_FIELD", "字段未在模板中定义"));
                continue;
            }
            var paired = field.get("paired");
            var value = values.get(key);
            if (paired != null && paired.isObject() && value.isObject()) {
                Set<String> sides = new HashSet<>();
                for (JsonNode side : paired.path("sides")) sides.add(side.path("code").asString());
                for (String side : value.propertyNames())
                    if (!sides.contains(side))
                        errors.add(
                                new FieldValidationError(
                                        key + "." + side, "UNKNOWN_FIELD", "成对参数侧未在模板中定义"));
            }
        }
    }

    private void checkReferences(
            UUID actor,
            UUID classId,
            UUID versionId,
            JsonNode definition,
            JsonNode values,
            UUID modelId,
            Map<String, JsonNode> retained,
            List<FieldValidationError> errors) {
        var groups = new TreeMap<String, Map<String, JsonNode>>();
        for (var field : definition.path("fields")) {
            String code = field.path("code").asString(), type = field.path("type").asString();
            var value = values.get(code);
            if ((type.startsWith("REF_") || "FILE".equals(type))
                    && value != null
                    && !value.isNull()
                    && !("FILE".equals(type) && value.isArray() && value.isEmpty()))
                groups.computeIfAbsent(type, ignored -> new TreeMap<>())
                        .put(code, value.deepCopy());
        }
        for (var entry : groups.entrySet()) {
            var kept = new TreeMap<String, JsonNode>();
            entry.getValue()
                    .forEach(
                            (code, value) -> {
                                if (value.equals(retained.get(code))) kept.put(code, value);
                            });
            var expected =
                    new AttrDefaultReferenceContext(
                            actor,
                            classId,
                            versionId,
                            entry.getKey(),
                            entry.getValue(),
                            modelId,
                            kept);
            var providers = new ArrayList<AttrDefaultReferenceValidator>();
            for (var candidate : referenceValidators) {
                String type = candidate.fieldType();
                same(actor);
                if (entry.getKey().equals(type) && candidate.supports(expected))
                    providers.add(candidate);
                same(actor);
            }
            if (providers.isEmpty()) {
                entry.getValue()
                        .keySet()
                        .forEach(
                                code ->
                                        errors.add(
                                                new FieldValidationError(
                                                        code,
                                                        "REFERENCE_VALIDATION_UNAVAILABLE",
                                                        "缺少可信引用归属校验，不能保存此默认引用")));
                continue;
            }
            if (providers.size() != 1) throw denied();
            guards.getFirst().lockWritableTarget(classId);
            same(actor);
            var receipt = providers.getFirst().requireAllowed(expected);
            same(actor);
            if (receipt == null || !expected.equals(receipt)) throw denied();
            guards.getFirst().lockWritableTarget(classId);
            same(actor);
        }
    }

    void bindModel(
            UUID modelId,
            UUID classId,
            UUID versionId,
            JsonNode values,
            Map<String, JsonNode> retained) {
        UUID actor = actor();
        if (modelId == null
                || guards.size() != 1
                || !TransactionSynchronizationManager.isActualTransactionActive()) throw denied();
        guards.getFirst().lockWritableTarget(classId);
        same(actor);
        if (versionId == null || values == null || values.isEmpty()) return;
        var template = current(actor, classId, versionId);
        var files = new TreeMap<String, JsonNode>();
        var kept = new TreeMap<String, JsonNode>();
        for (var field : template.definition().path("fields")) {
            String code = field.path("code").asString();
            var value = values.get(code);
            if ("FILE".equals(field.path("type").asString())
                    && value != null
                    && !value.isNull()
                    && !value.isEmpty()) {
                files.put(code, value.deepCopy());
                if (value.equals(retained.get(code))) kept.put(code, value.deepCopy());
            }
        }
        if (files.isEmpty()) return;
        var expected =
                new AttrDefaultReferenceContext(
                        actor, classId, versionId, "FILE", files, modelId, kept);
        var candidates = new ArrayList<AttrDefaultReferenceValidator>();
        for (var candidate : referenceValidators) {
            if ("FILE".equals(candidate.fieldType()) && candidate.supports(expected))
                candidates.add(candidate);
            same(actor);
        }
        if (candidates.size() != 1) throw denied();
        var receipt = candidates.getFirst().bind(expected);
        same(actor);
        if (!expected.equals(receipt)) throw denied();
        guards.getFirst().lockWritableTarget(classId);
        same(actor);
        var after = current(actor, classId, versionId);
        if (!template.templateId().equals(after.templateId())
                || !template.definition().equals(after.definition()))
            throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p.userId();
    }

    private void same(UUID actor) {
        if (!actor.equals(actor())) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}

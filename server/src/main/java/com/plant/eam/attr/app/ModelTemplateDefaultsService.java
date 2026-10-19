package com.plant.eam.attr.app;

import com.plant.eam.attr.api.*;
import com.plant.eam.attr.spi.*;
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
@NoDataScope(reason = "Q-493：唯一型号拥有SPI核写范围并捕获锁后旧值；历史字段类型只读attr自有版本，引用另由真实提供方授权")
public class ModelTemplateDefaultsService implements ModelTemplateDefaultsApi {
    private final ClassTemplateDefaultsService defaults;
    private final ClassTemplateReferenceApi references;
    private final List<AttrModelDefaultsSourceProvider> providers;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Object transactionKey = new Object();

    public ModelTemplateDefaultsService(
            ClassTemplateDefaultsService defaults,
            ClassTemplateReferenceApi references,
            List<AttrModelDefaultsSourceProvider> providers,
            JdbcTemplate jdbc,
            ObjectMapper mapper) {
        this.defaults = Objects.requireNonNull(defaults);
        this.references = Objects.requireNonNull(references);
        this.providers = List.copyOf(providers);
        this.jdbc = Objects.requireNonNull(jdbc);
        this.mapper = Objects.requireNonNull(mapper);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ClassTemplateDefaultsResult validateForModel(
            UUID modelId, UUID classId, UUID versionId, JsonNode values, boolean creation) {
        UUID actor = actor();
        if (modelId == null
                || classId == null
                || providers.size() != 1
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) throw denied();
        var cache = cache();
        var stored = cache.get(modelId);
        var source = stored == null ? null : stored.source();
        if (source == null) {
            source = providers.getFirst().capture(modelId, classId, creation);
            same(actor);
            if (source == null
                    || !actor.equals(source.actorId())
                    || !modelId.equals(source.modelId())
                    || !classId.equals(source.classId())
                    || creation != source.creation()
                    || (creation
                            && (source.previousTemplateVersionId() != null
                                    || (source.previousValues() != null
                                            && !source.previousValues().isEmpty()))))
                throw denied();
            cache.put(modelId, new Stored(source, null, null));
        }
        if (!actor.equals(source.actorId())
                || !classId.equals(source.classId())
                || creation != source.creation()) throw denied();
        // Q-496：每次校验先清除旧成功状态，失败后不能绑定上一次请求的附件。
        cache.put(modelId, new Stored(source, null, null));
        providers.getFirst().requireCurrent(source);
        same(actor);
        var current = versionId == null ? null : references.requireCurrent(classId, versionId);
        same(actor);
        // 无引用参数仍沿原入口，保留原值校验和异常回执的既有边界。
        ClassTemplateDefaultsResult result;
        if (current != null && hasReferences(current.definition(), values)) {
            result =
                    defaults.validateModel(
                            classId,
                            versionId,
                            values,
                            modelId,
                            retained(source, current.definition(), values));
        } else result = defaults.validate(classId, versionId, values);
        same(actor);
        providers.getFirst().requireCurrent(source);
        same(actor);
        if (result != null
                && result.validation() != null
                && result.validation().valid()
                && result.validation().errors().isEmpty()
                && result.values() != null)
            cache.put(modelId, new Stored(source, result.templateVersionId(), result.values()));
        return result;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void bindForModel(UUID modelId) {
        UUID actor = actor();
        if (providers.size() != 1
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) throw denied();
        var stored = cache().get(modelId);
        if (stored == null || stored.values() == null || !actor.equals(stored.source().actorId()))
            throw denied();
        var source = stored.source();
        providers.getFirst().requireCurrent(source);
        same(actor);
        var current =
                stored.versionId() == null
                        ? null
                        : references.requireCurrent(source.classId(), stored.versionId());
        same(actor);
        var retained =
                current == null
                        ? Map.<String, JsonNode>of()
                        : retained(source, current.definition(), stored.values());
        defaults.bindModel(
                modelId, source.classId(), stored.versionId(), stored.values(), retained);
        same(actor);
        providers.getFirst().requireCurrent(source);
        same(actor);
    }

    private boolean hasReferences(JsonNode definition, JsonNode values) {
        if (values == null || !values.isObject() || values.isEmpty()) return false;
        var types = typesOf(definition);
        return values.propertyNames().stream()
                .anyMatch(
                        code -> {
                            String type = types.get(code);
                            JsonNode value = values.get(code);
                            return type != null
                                    && (type.startsWith("REF_") || "FILE".equals(type))
                                    && value != null
                                    && !value.isNull()
                                    && !(value.isArray() && value.isEmpty());
                        });
    }

    private Map<String, JsonNode> retained(
            AttrModelDefaultsSource source, JsonNode definition, JsonNode values) {
        var result = new TreeMap<String, JsonNode>();
        var before = source.previousValues();
        if (source.creation()
                || source.previousTemplateVersionId() == null
                || before == null
                || !before.isObject()) return result;
        var oldTypes = fieldTypes(source.previousTemplateVersionId());
        var newTypes = typesOf(definition);
        for (String code : values.propertyNames()) {
            String type = newTypes.get(code);
            if (type != null
                    && type.equals(oldTypes.get(code))
                    && (type.startsWith("REF_") || "FILE".equals(type))
                    && values.get(code).equals(before.get(code)))
                result.put(code, values.get(code).deepCopy());
        }
        return result;
    }

    private Map<String, String> fieldTypes(UUID versionId) {
        var rows =
                jdbc.query(
                        "select v.definition::text from sys.attr_template_version v join sys.attr_template t on t.id=v.template_id where v.id=? and t.target_kind='EQUIP_CLASS' for share of v,t",
                        (rs, n) -> mapper.readTree(rs.getString(1)),
                        versionId);
        if (rows.size() != 1 || !rows.getFirst().isObject()) throw denied();
        return typesOf(rows.getFirst());
    }

    private Map<String, String> typesOf(JsonNode definition) {
        var result = new HashMap<String, String>();
        for (var field : definition.path("fields"))
            result.put(field.path("code").asString(), field.path("type").asString());
        return result;
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, Stored> cache() {
        var existing = TransactionSynchronizationManager.getResource(transactionKey);
        if (existing != null) return (Map<UUID, Stored>) existing;
        var result = new HashMap<UUID, Stored>();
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

    private record Stored(AttrModelDefaultsSource source, UUID versionId, JsonNode values) {
        private Stored {
            values = values == null ? null : values.deepCopy();
        }

        @Override
        public JsonNode values() {
            return values == null ? null : values.deepCopy();
        }
    }
}

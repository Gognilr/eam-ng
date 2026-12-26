package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.attr.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.file.api.FileBusinessReferenceApi;
import com.plant.eam.org.api.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;

@Service
@NoDataScope(
        reason = "Q-517/533：固定父权限/version/WRITE及服务器旧源；目标经拥有方API和asset自有共享锁，文件只经file API，无型号权限或跨表访问")
public class EquipmentValuesService {
    // hardcode-ok: 负责人Q-517明确的新设备引用四状态。
    private static final Set<String> EQUIPMENT_STATES =
            Set.of("RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED");
    private final EquipmentReferenceSourceService sources;
    private final EquipmentStatusWriteGuard guard;
    private final ClassScopedValuesApi templates;
    private final OrgUnitVisibleReferenceApi organizations;
    private final OrgPersonReferenceApi people;
    private final LocationApi locations;
    private final EquipmentApi equipments;
    private final FileBusinessReferenceApi files;
    private final JdbcTemplate jdbc;

    public EquipmentValuesService(
            EquipmentReferenceSourceService sources,
            EquipmentStatusWriteGuard guard,
            ClassScopedValuesApi templates,
            OrgUnitVisibleReferenceApi organizations,
            OrgPersonReferenceApi people,
            LocationApi locations,
            EquipmentApi equipments,
            FileBusinessReferenceApi files,
            JdbcTemplate jdbc) {
        this.sources = sources;
        this.guard = guard;
        this.templates = templates;
        this.organizations = organizations;
        this.people = people;
        this.locations = locations;
        this.equipments = equipments;
        this.files = files;
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ClassScopedValuesResult field(UUID id, Integer version, UUID template, JsonNode input) {
        return validate(
                new Context(sources.field(id, version), version, id, false), template, input);
    }

    /** Q-542：旧源只在写前捕获，目标类独立用于当前模板校验；回执不能跨事务使用。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public FieldChange prepareFieldChange(
            UUID id, Integer version, UUID targetClass, UUID template, JsonNode input) {
        if (targetClass == null || input == null || !input.isObject())
            throw new BizException(CommonErrors.BAD_REQUEST);
        var source = sources.field(id, version);
        var token = new TransactionSynchronization() {};
        TransactionSynchronizationManager.registerSynchronization(token);
        var context = new Context(source, version, id, false, targetClass, source.classId());
        var result = validate(context, template, input);
        var definition = templates.requireFields(targetClass, template);
        check(context);
        if (definition == null) throw denied();
        return new FieldChange(source, targetClass, template, input, result, definition, token);
    }

    public final class FieldChange {
        private final EquipmentReferenceSourceService.Source source;
        private final UUID targetClass, template;
        private final JsonNode input;
        private final ClassScopedValuesResult result;
        private final TemplateVersionRef definition;
        private final TransactionSynchronization token;

        private FieldChange(
                EquipmentReferenceSourceService.Source source,
                UUID targetClass,
                UUID template,
                JsonNode input,
                ClassScopedValuesResult result,
                TemplateVersionRef definition,
                TransactionSynchronization token) {
            this.source = source;
            this.targetClass = targetClass;
            this.template = template;
            this.input = input.deepCopy();
            this.result = result;
            this.definition = definition;
            this.token = token;
        }

        public ClassScopedValuesResult result() {
            return result;
        }

        public void verify(int currentVersion) {
            if (!TransactionSynchronizationManager.isActualTransactionActive()
                    || !TransactionSynchronizationManager.isSynchronizationActive()
                    || !TransactionSynchronizationManager.getSynchronizations().contains(token))
                throw denied();
            var current =
                    validate(
                            new Context(
                                    source,
                                    currentVersion,
                                    source.equipmentId(),
                                    false,
                                    targetClass,
                                    targetClass),
                            template,
                            input);
            if (!result.equals(current)
                    || !definition.equals(templates.requireFields(targetClass, template)))
                throw new BizException(CommonErrors.VERSION_CONFLICT);
            check(
                    new Context(
                            source,
                            currentVersion,
                            source.equipmentId(),
                            false,
                            targetClass,
                            targetClass));
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ClassScopedValuesResult subRow(
            UUID id,
            Integer version,
            String code,
            UUID sourceRowId,
            UUID template,
            JsonNode input) {
        return validate(
                new Context(sources.subRow(id, version, code, sourceRowId), version, id, false),
                template,
                input);
    }

    /** 新专属履历无可保留旧值；eventId由保存命令分配，绑定在插入事件后执行。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public ClassScopedValuesResult record(
            UUID id, Integer version, String code, UUID eventId, UUID template, JsonNode input) {
        var locked = guard.lockForRecord(id, version);
        if (eventId == null) throw new BizException(CommonErrors.BAD_REQUEST);
        var source =
                new EquipmentReferenceSourceService.Source(
                        locked.actorId(),
                        id,
                        locked.equipment().classId(),
                        "RECORD",
                        code,
                        null,
                        null,
                        null,
                        new HistoricalReferenceValues(null, "RECORD", code, Map.of()));
        return validate(new Context(source, version, eventId, true), template, input);
    }

    // 尚未建账时以空历史检查模板及新引用，不得借用旧档案的保留资格。
    void validateCreation(
            UUID actor,
            UUID id,
            UUID owner,
            String specialty,
            String domain,
            UUID classification,
            UUID template,
            JsonNode input) {
        var source =
                new EquipmentReferenceSourceService.Source(
                        actor,
                        id,
                        classification,
                        "FIELD",
                        null,
                        null,
                        null,
                        null,
                        new com.plant.eam.attr.api.HistoricalReferenceValues(
                                null, "FIELD", null, Map.of()));
        validate(
                new Context(
                        source,
                        null,
                        id,
                        false,
                        classification,
                        classification,
                        () -> {
                            if (!actor.equals(
                                    guard.authorizeCreation(id, owner, specialty, domain)))
                                throw denied();
                        }),
                template,
                input);
    }

    private ClassScopedValuesResult validate(
            Context context, UUID expectedVersion, JsonNode input) {
        check(context);
        var source = context.source();
        var result =
                templates.validate(
                        context.targetClass(),
                        expectedVersion,
                        source.scope(),
                        source.scopeCode(),
                        input);
        check(context);
        if (result == null
                || !Objects.equals(expectedVersion, result.templateVersionId())
                || result.validation().valid() != result.validation().errors().isEmpty())
            throw denied();
        if (!result.validation().valid())
            throw new BizException(AssetErrors.EQUIPMENT_PARAMETERS_INVALID);
        if (result.values() == null || !result.values().isObject()) throw denied();
        var old = source.references().values();
        for (var typeEntry : result.referenceValues().entrySet()) {
            String type = typeEntry.getKey();
            if (!Set.of("REF_ORG", "REF_PERSON", "REF_LOCATION", "REF_EQUIPMENT", "FILE")
                    .contains(type)) throw denied();
            var targets = new TreeSet<UUID>();
            for (var field : typeEntry.getValue().entrySet()) {
                var value = field.getValue();
                if (!Objects.equals(value, result.values().get(field.getKey()))) throw denied();
                // 规格：Q-517。只有服务器原分区中同字段、类型、原值才保留；FILE必须另核真实归属。
                if (!"FILE".equals(type)
                        && value.equals(old.getOrDefault(type, Map.of()).get(field.getKey())))
                    continue;
                if ("FILE".equals(type)) {
                    if (!value.isArray()) throw denied();
                    for (var file : value) targets.add(uuid(file));
                } else targets.add(uuid(value));
            }
            for (UUID id : targets) {
                check(context);
                switch (type) {
                    case "REF_ORG" -> {
                        if (!id.equals(organizations.lockActiveVisible(id))) throw denied();
                    }
                    case "REF_PERSON" -> {
                        if (!id.equals(people.lockActiveVisible(id))) throw denied();
                    }
                    case "REF_LOCATION" -> location(context, id);
                    case "REF_EQUIPMENT" -> equipment(context, id);
                    case "FILE" -> {
                        if (!id.equals(
                                files.requireAttachable(
                                        id,
                                        context.record() ? "EQUIPMENT_EVENT" : "EQUIPMENT",
                                        context.documentId()))) throw denied();
                    }
                    default -> throw denied();
                }
                check(context);
            }
        }
        check(context);
        return result;
    }

    private void location(Context context, UUID id) {
        var before = locations.get(id);
        check(context);
        if (before == null || !id.equals(before.id())) throw denied();
        var locked =
                jdbc.queryForList(
                        "select status from asset.location where id=? for share", String.class, id);
        check(context);
        var after = locations.get(id);
        check(context);
        if (after == null || !id.equals(after.id()) || locked.size() != 1) throw denied();
        if (!"ACTIVE".equals(locked.getFirst()) || !"ACTIVE".equals(after.status()))
            throw new BizException(AssetErrors.LOCATION_ACTION_INVALID);
    }

    private void equipment(Context context, UUID id) {
        var before = equipments.get(id);
        check(context);
        if (before == null || !id.equals(before.id())) throw denied();
        var locked =
                jdbc.queryForList(
                        "select use_status from asset.equipment where id=? for share",
                        String.class,
                        id);
        check(context);
        var after = equipments.get(id);
        check(context);
        if (after == null || !id.equals(after.id()) || locked.size() != 1) throw denied();
        if (!EQUIPMENT_STATES.contains(locked.getFirst())
                || !EQUIPMENT_STATES.contains(after.useStatus()))
            throw new BizException(AssetErrors.EQUIPMENT_REFERENCE_INVALID);
    }

    private void check(Context context) {
        UUID actor = context.source().actorId();
        same(actor);
        if (context.creationCheck != null) {
            context.creationCheck.run();
            same(actor);
            return;
        }
        var locked =
                context.record()
                        ? guard.lockForRecord(context.source().equipmentId(), context.version())
                        : guard.lockForEdit(context.source().equipmentId(), context.version());
        if (!actor.equals(locked.actorId())
                || !context.persistedClass().equals(locked.equipment().classId())) throw denied();
        same(actor);
    }

    private UUID uuid(JsonNode value) {
        if (value == null || !value.isTextual()) throw denied();
        try {
            return UUID.fromString(value.asString());
        } catch (IllegalArgumentException ex) {
            throw denied();
        }
    }

    private void same(UUID actor) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal principal)
                || !actor.equals(principal.userId())) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private record Context(
            EquipmentReferenceSourceService.Source source,
            Integer version,
            UUID documentId,
            boolean record,
            UUID targetClass,
            UUID persistedClass,
            Runnable creationCheck) {
        private Context(
                EquipmentReferenceSourceService.Source source,
                Integer version,
                UUID documentId,
                boolean record,
                UUID targetClass,
                UUID persistedClass) {
            this(source, version, documentId, record, targetClass, persistedClass, null);
        }

        private Context(
                EquipmentReferenceSourceService.Source source,
                Integer version,
                UUID documentId,
                boolean record) {
            this(source, version, documentId, record, source.classId(), source.classId());
        }
    }
}

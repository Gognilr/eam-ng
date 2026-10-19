package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.attr.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.file.api.FileBusinessReferenceApi;
import com.plant.eam.org.api.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(
        reason =
                "Q-572：edit/父WRITE/version锁后固定ID取服务器旧登记；模板/历史/ORG/PERSON/FILE经拥有方API，asset目标只共享锁自有表")
public class SpecialRegistrationValuesCoordinator {
    // hardcode-ok: Q-570明确登记新增设备REF的四状态资格。
    private static final Set<String> EQUIPMENT_STATES =
            Set.of("RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED");
    private final SpecialRegistrationEligibilityGuard eligibility;
    private final EquipmentStatusWriteGuard guard;
    private final SpecialRegistrationValuesApi templates;
    private final OrgUnitVisibleReferenceApi organizations;
    private final OrgPersonReferenceApi people;
    private final LocationApi locations;
    private final EquipmentApi equipments;
    private final FileBusinessReferenceApi files;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Object sourceKey = new Object();

    public SpecialRegistrationValuesCoordinator(
            SpecialRegistrationEligibilityGuard eligibility,
            EquipmentStatusWriteGuard guard,
            SpecialRegistrationValuesApi templates,
            OrgUnitVisibleReferenceApi organizations,
            OrgPersonReferenceApi people,
            LocationApi locations,
            EquipmentApi equipments,
            FileBusinessReferenceApi files,
            JdbcTemplate jdbc,
            ObjectMapper mapper) {
        this.eligibility = eligibility;
        this.guard = guard;
        this.templates = templates;
        this.organizations = organizations;
        this.people = people;
        this.locations = locations;
        this.equipments = equipments;
        this.files = files;
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Prepared prepare(UUID id, Integer parentVersion, UUID templateVersion, JsonNode input) {
        eligibility.require(id, parentVersion, templateVersion, input);
        var source = source(id, parentVersion);
        var copied = input == null ? null : input.deepCopy();
        var receipt = validate(source, parentVersion, templateVersion, copied);
        var token = new TransactionSynchronization() {};
        TransactionSynchronizationManager.registerSynchronization(token);
        return new Prepared(source, templateVersion, copied, receipt, token);
    }

    public final class Prepared {
        private final Source source;
        private final UUID templateVersion;
        private final JsonNode input;
        private final Receipt receipt;
        private final TransactionSynchronization token;

        private Prepared(
                Source source,
                UUID templateVersion,
                JsonNode input,
                Receipt receipt,
                TransactionSynchronization token) {
            this.source = source;
            this.templateVersion = templateVersion;
            this.input = input;
            this.receipt = receipt;
            this.token = token;
        }

        public JsonNode values() {
            return receipt.normalized() == null ? null : receipt.normalized().deepCopy();
        }

        public UUID templateVersionId() {
            return templateVersion;
        }

        public Set<UUID> fileIds() {
            return receipt.files();
        }

        public void verify(int currentParentVersion) {
            if (!TransactionSynchronizationManager.isActualTransactionActive()
                    || !TransactionSynchronizationManager.isSynchronizationActive()
                    || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                    || !TransactionSynchronizationManager.getSynchronizations().contains(token))
                throw denied();
            if (!receipt.equals(validate(source, currentParentVersion, templateVersion, input)))
                throw changed();
        }
    }

    private Source source(UUID id, Integer version) {
        var locked = guard.lockForEdit(id, version);
        var cached = cache();
        JsonNode row = stored(id);
        var previous = cached.get(id);
        if (previous != null) {
            check(previous, version);
            if (!Objects.equals(previous.registration(), row)) throw changed();
            return previous;
        }
        var auth = SecurityContextHolder.getContext().getAuthentication();
        UUID oldVersion =
                row == null || row.path("attr_version_id").isNull()
                        ? null
                        : UUID.fromString(row.path("attr_version_id").asString());
        JsonNode oldValues = row == null ? null : row.get("attrs");
        if (oldValues != null && oldValues.isNull()) oldValues = null;
        var typed =
                oldVersion == null
                        ? new HistoricalReferenceValues(null, "FIELD", null, Map.of())
                        : templates.describeHistorical(oldVersion, oldValues);
        if (typed == null
                || !Objects.equals(oldVersion, typed.versionId())
                || !"FIELD".equals(typed.scope())
                || typed.scopeCode() != null) throw denied();
        var result =
                new Source(
                        id,
                        locked.actorId(),
                        auth,
                        kind(id),
                        row == null ? null : row.deepCopy(),
                        typed);
        check(result, version);
        if (!Objects.equals(row, stored(id))) throw changed();
        cached.put(id, result);
        return result;
    }

    private Receipt validate(Source source, Integer version, UUID templateVersion, JsonNode input) {
        check(source, version);
        var selected = eligibility.require(source.id(), version, templateVersion, input);
        check(source, version);
        if (selected.isEmpty())
            return new Receipt(
                    Optional.empty(),
                    input == null || input.isNull() ? null : input.deepCopy(),
                    Set.of());
        var definition = templates.requireFields(source.kind(), templateVersion);
        if (definition == null || !selected.get().equals(definition)) throw changed();
        var result = templates.validate(source.kind(), templateVersion, input);
        check(source, version);
        if (result == null
                || !templateVersion.equals(result.templateVersionId())
                || result.validation().valid() != result.validation().errors().isEmpty())
            throw denied();
        if (!result.validation().valid()) throw new BizException(CommonErrors.VALIDATION_FAILED);
        if (result.values() == null || !result.values().isObject()) throw denied();
        var old = source.references().values();
        var attached = new TreeSet<UUID>();
        for (var typeEntry : result.referenceValues().entrySet()) {
            String type = typeEntry.getKey();
            if (!Set.of("REF_ORG", "REF_PERSON", "REF_LOCATION", "REF_EQUIPMENT", "FILE")
                    .contains(type)) throw denied();
            var targets = new TreeSet<UUID>();
            for (var field : typeEntry.getValue().entrySet()) {
                var value = field.getValue();
                if (!value.equals(result.values().get(field.getKey()))) throw denied();
                // 规格：Q-570，只保留服务器旧登记的同字段/类型/原值；FILE从不历史豁免。
                if (!"FILE".equals(type)
                        && value.equals(old.getOrDefault(type, Map.of()).get(field.getKey())))
                    continue;
                if ("FILE".equals(type)) {
                    if (!value.isArray()) throw denied();
                    for (var file : value) targets.add(uuid(file));
                    attached.addAll(targets);
                } else targets.add(uuid(value));
            }
            for (UUID target : targets) {
                check(source, version);
                switch (type) {
                    case "REF_ORG" -> {
                        if (!target.equals(organizations.lockActiveVisible(target))) throw denied();
                    }
                    case "REF_PERSON" -> {
                        if (!target.equals(people.lockActiveVisible(target))) throw denied();
                    }
                    case "REF_LOCATION" -> location(source, version, target);
                    case "REF_EQUIPMENT" -> equipment(source, version, target);
                    case "FILE" -> {
                        if (!target.equals(
                                files.requireAttachable(target, "EQUIPMENT", source.id())))
                            throw denied();
                    }
                    default -> throw denied();
                }
                check(source, version);
            }
        }
        if (!definition.equals(templates.requireFields(source.kind(), templateVersion)))
            throw changed();
        check(source, version);
        return new Receipt(
                Optional.of(copy(definition)),
                result.values(),
                Collections.unmodifiableSet(attached));
    }

    private void location(Source source, Integer version, UUID id) {
        var before = locations.get(id);
        check(source, version);
        if (before == null || !id.equals(before.id())) throw denied();
        var state =
                jdbc.queryForList(
                        "select status from asset.location where id=? for share", String.class, id);
        var after = locations.get(id);
        check(source, version);
        if (after == null || !id.equals(after.id()) || state.size() != 1) throw denied();
        if (!"ACTIVE".equals(state.getFirst()) || !"ACTIVE".equals(after.status()))
            throw new BizException(AssetErrors.LOCATION_ACTION_INVALID);
    }

    private void equipment(Source source, Integer version, UUID id) {
        var before = equipments.get(id);
        check(source, version);
        if (before == null || !id.equals(before.id())) throw denied();
        var state =
                jdbc.queryForList(
                        "select use_status from asset.equipment where id=? for share",
                        String.class,
                        id);
        var after = equipments.get(id);
        check(source, version);
        if (after == null || !id.equals(after.id()) || state.size() != 1) throw denied();
        if (!EQUIPMENT_STATES.contains(state.getFirst())
                || !EQUIPMENT_STATES.contains(after.useStatus()))
            throw new BizException(AssetErrors.EQUIPMENT_REFERENCE_INVALID);
    }

    private void check(Source source, Integer version) {
        if (source.authentication() == null
                || SecurityContextHolder.getContext().getAuthentication()
                        != source.authentication()) throw denied();
        var locked = guard.lockForEdit(source.id(), version);
        if (!source.actor().equals(locked.actorId())) throw denied();
        if (!source.kind().equals(kind(source.id()))) throw changed();
    }

    private JsonNode stored(UUID id) {
        var rows =
                jdbc.query(
                        "select to_jsonb(r) from asset.special_equipment_reg r where equipment_id=? for update",
                        (rs, n) -> mapper.readTree(rs.getString(1)),
                        id);
        if (rows.size() > 1) throw denied();
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private String kind(UUID id) {
        return jdbc.queryForObject(
                "select se_kind_code from asset.equipment where id=?", String.class, id);
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, Source> cache() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
        var old = TransactionSynchronizationManager.getResource(sourceKey);
        if (old != null) return (Map<UUID, Source>) old;
        var result = new HashMap<UUID, Source>();
        TransactionSynchronizationManager.bindResource(sourceKey, result);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void suspend() {
                        TransactionSynchronizationManager.unbindResource(sourceKey);
                    }

                    @Override
                    public void resume() {
                        TransactionSynchronizationManager.bindResource(sourceKey, result);
                    }

                    @Override
                    public void afterCompletion(int status) {
                        TransactionSynchronizationManager.unbindResourceIfPossible(sourceKey);
                    }
                });
        return result;
    }

    private UUID uuid(JsonNode node) {
        if (node == null || !node.isTextual()) throw denied();
        try {
            return UUID.fromString(node.asString());
        } catch (IllegalArgumentException e) {
            throw denied();
        }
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

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException changed() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private record Source(
            UUID id,
            UUID actor,
            Authentication authentication,
            String kind,
            JsonNode registration,
            HistoricalReferenceValues references) {}

    private record Receipt(
            Optional<TemplateVersionRef> definition, JsonNode normalized, Set<UUID> files) {}
}

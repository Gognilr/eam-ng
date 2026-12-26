package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.attr.api.ClassScopedValuesResult;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.FileBusinessReferenceApi;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
@NoDataScope(
        reason = "Q-539/542：edit/父WRITE/version及新引用守卫；固定绑定SQL只写asset自有父，字段历史/参数/文件经拥有方API，同事务提交前复核")
public class EquipmentUpdateService {
    private static final Map<String, String> FIELDS =
            Map.ofEntries(
                    Map.entry("name", "name"),
                    Map.entry("classId", "class_id"),
                    Map.entry("manufacturerId", "manufacturer_id"),
                    Map.entry("modelId", "model_id"),
                    Map.entry("serialNo", "serial_no"),
                    Map.entry("manufactureDate", "manufacture_date"),
                    Map.entry("commissionDate", "commission_date"),
                    Map.entry("specialEquipment", "special_equipment"),
                    Map.entry("seKindCode", "se_kind_code"),
                    Map.entry("seCatalogCode", "se_catalog_code"),
                    Map.entry("assetCategoryCode", "asset_category_code"),
                    Map.entry("finAssetNo", "fin_asset_no"),
                    Map.entry("designTagNo", "design_tag_no"),
                    Map.entry("dynamicSealCount", "dynamic_seal_count"),
                    Map.entry("staticSealCount", "static_seal_count"),
                    Map.entry("remark", "remark"));
    private final EquipmentMasterReviews reviews;
    private final JdbcTemplate jdbc;
    private final EquipmentStatusWriteGuard guard;
    private final EquipmentMasterReferenceService references;
    private final EquipmentMasterChangeService changes;
    private final EquipmentValuesService values;
    private final FileBusinessReferenceApi files;
    private final EquipmentMetadataValidator metadata;
    private final ObjectMapper mapper;
    private final ApplicationEventPublisher events;

    public EquipmentUpdateService(
            EquipmentMasterReviews reviews,
            JdbcTemplate jdbc,
            EquipmentStatusWriteGuard guard,
            EquipmentMasterReferenceService references,
            EquipmentMasterChangeService changes,
            EquipmentValuesService values,
            FileBusinessReferenceApi files,
            EquipmentMetadataValidator metadata,
            ObjectMapper mapper,
            ApplicationEventPublisher events) {
        this.reviews = reviews;
        this.jdbc = jdbc;
        this.guard = guard;
        this.references = references;
        this.changes = changes;
        this.values = values;
        this.files = files;
        this.metadata = metadata;
        this.mapper = mapper;
        this.events = events;
    }

    @Transactional
    public EquipmentUpdatedRef update(UUID id, EquipmentUpdateRequest request) {
        return process(id, request, "SINGLE", null);
    }

    @Transactional
    public UUID submitUpdate(UUID id, EquipmentUpdateRequest request) {
        var lines = new java.util.ArrayList<EquipmentMasterReviews.Line>();
        process(id, request, "SINGLE", lines);
        return reviews.submit(lines);
    }

    EquipmentUpdatedRef process(
            UUID id,
            EquipmentUpdateRequest request,
            String origin,
            java.util.List<EquipmentMasterReviews.Line> preview) {
        if (request == null) throw badRequest();
        var locked = guard.lockForEdit(id, request.getVersion());
        UUID actor = locked.actorId();
        ObjectNode original = (ObjectNode) changes.fields(id, request.getVersion());
        ObjectNode desired = original.deepCopy();
        JsonNode input = mapper.valueToTree(request);
        boolean supplied = false;
        for (var entry : FIELDS.entrySet())
            if (request.provided(entry.getKey())) {
                supplied = true;
                desired.set(
                        entry.getValue(),
                        input.has(entry.getKey())
                                ? input.get(entry.getKey()).deepCopy()
                                : mapper.getNodeFactory().nullNode());
            }
        boolean parameters = request.provided("attrs");
        if ((!supplied && !parameters) || parameters != request.provided("attrVersionId"))
            throw badRequest();
        UUID targetClass = uuid(desired, "class_id");
        boolean changedClass = !Objects.equals(uuid(original, "class_id"), targetClass);
        boolean changedReference =
                changedClass
                        || !original.get("manufacturer_id").equals(desired.get("manufacturer_id"))
                        || !original.get("model_id").equals(desired.get("model_id"));
        if (changedClass && !parameters) throw badRequest();
        var retained = history(id);
        if (changedReference) {
            var selected =
                    references.lockForEdit(
                            id,
                            request.getVersion(),
                            targetClass,
                            uuid(desired, "manufacturer_id"),
                            uuid(desired, "model_id"));
            desired.put("specialty_code", selected.classification().specialtyCode());
            desired.put("domain_code", selected.classification().domainCode());
        }
        metadata.validate(original, desired);
        EquipmentValuesService.FieldChange parameterReceipt =
                parameters
                        ? values.prepareFieldChange(
                                id,
                                request.getVersion(),
                                targetClass,
                                request.getAttrVersionId(),
                                request.getAttrs())
                        : null;
        ClassScopedValuesResult validated =
                parameterReceipt == null ? null : parameterReceipt.result();
        if (validated != null) {
            var parametersNode = mapper.createObjectNode();
            parametersNode.set("attrs", validated.values());
            parametersNode.put("attr_version_id", validated.templateVersionId().toString());
            desired.set("parameters", parametersNode);
        }
        if (preview != null) {
            if ("FORM".equals(origin) || reviews.important(original, desired))
                preview.add(reviews.change(origin, locked.equipment(), original, desired));
            return null;
        }
        int next =
                changes.updateFrom(
                        origin,
                        id,
                        request.getVersion(),
                        desired,
                        () -> {
                            try {
                                write(id, desired, parameters);
                            } catch (DataIntegrityViolationException failure) {
                                for (Throwable cause = failure;
                                        cause != null;
                                        cause = cause.getCause())
                                    if (cause instanceof SQLException sql
                                            && "23505".equals(sql.getSQLState()))
                                        throw new BizException(
                                                com.plant.eam.asset.domain.AssetErrors
                                                        .EQUIPMENT_DUPLICATE);
                                throw failure;
                            }
                        });
        if (validated != null) {
            var ids = new TreeSet<UUID>();
            validated
                    .referenceValues()
                    .getOrDefault("FILE", Map.of())
                    .values()
                    .forEach(
                            array ->
                                    array.forEach(file -> ids.add(UUID.fromString(file.asText()))));
            for (UUID file : ids) files.bind(file, "EQUIPMENT", id);
        }
        Runnable verify =
                () -> {
                    if (!actor.equals(guard.lockForEdit(id, next).actorId())) throw denied();
                    if (!retained.equals(history(id))) throw conflict();
                    metadata.validate(original, desired);
                    if (parameterReceipt != null) parameterReceipt.verify(next);
                    if (!desired.equals(changes.fields(id, next))) throw conflict();
                };
        verify.run();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw denied();
                        verify.run();
                    }
                });
        if (changedClass) {
            // Q-545：取Q-540通过注入Clock保存的同次变更时刻，不另生成通知时间。
            OffsetDateTime at =
                    jdbc.queryForObject(
                            "select updated_at from asset.equipment where id=? and version=?",
                            (rs, n) -> rs.getObject(1, OffsetDateTime.class),
                            id,
                            next);
            events.publishEvent(
                    new EquipmentClassChanged(id, uuid(original, "class_id"), targetClass, at));
        }
        events.publishEvent(new EquipmentSearchIndexer.Changed(id));
        return new EquipmentUpdatedRef(id, next);
    }

    private void write(UUID id, ObjectNode n, boolean replaceParameters) {
        // Q-542：省略参数时保留数据库原值，不能让仅改名称或备注经过 JSON 浮点往返。
        var parameters = n.get("parameters");
        if (jdbc.update(
                        """
            update asset.equipment set name=?,class_id=?,specialty_code=?,domain_code=?,manufacturer_id=?,model_id=?,
                serial_no=?,manufacture_date=?,commission_date=?,special_equipment=?,se_kind_code=?,se_catalog_code=?,
                asset_category_code=?,fin_asset_no=?,design_tag_no=?,dynamic_seal_count=?,static_seal_count=?,remark=?,
                attrs=case when ? then cast(? as jsonb) else attrs end,
                attr_version_id=case when ? then cast(? as uuid) else attr_version_id end where id=?
            """,
                        text(n, "name"),
                        uuid(n, "class_id"),
                        text(n, "specialty_code"),
                        text(n, "domain_code"),
                        uuid(n, "manufacturer_id"),
                        uuid(n, "model_id"),
                        text(n, "serial_no"),
                        date(n, "manufacture_date"),
                        date(n, "commission_date"),
                        n.path("special_equipment").asBoolean(),
                        text(n, "se_kind_code"),
                        text(n, "se_catalog_code"),
                        text(n, "asset_category_code"),
                        text(n, "fin_asset_no"),
                        text(n, "design_tag_no"),
                        count(n, "dynamic_seal_count"),
                        count(n, "static_seal_count"),
                        text(n, "remark"),
                        replaceParameters,
                        !replaceParameters || parameters.get("attrs").isNull()
                                ? null
                                : parameters.get("attrs").toString(),
                        replaceParameters,
                        replaceParameters ? uuid(parameters, "attr_version_id") : null,
                        id)
                != 1) throw conflict();
    }

    private List<List<JsonNode>> history(UUID id) {
        return List.of(
                rows(
                        "select to_jsonb(r) from asset.equipment_sub_revision r where equipment_id=? order by id for share",
                        id),
                rows(
                        "select to_jsonb(r) from asset.equipment_sub_row r where equipment_id=? order by id for share",
                        id),
                rows(
                        "select to_jsonb(r) from asset.equipment_event r where equipment_id=? order by id for share",
                        id),
                rows(
                        "select to_jsonb(r) from asset.install_hist r where equipment_id=? order by id for share",
                        id));
    }

    private List<JsonNode> rows(String sql, UUID id) {
        return jdbc.query(sql, (rs, n) -> mapper.readTree(rs.getString(1)), id);
    }

    private static boolean changed(JsonNode a, JsonNode b, String field) {
        return !a.get(field).equals(b.get(field));
    }

    private static String text(JsonNode n, String key) {
        return n.get(key).isNull() ? null : n.get(key).asText();
    }

    private static UUID uuid(JsonNode n, String key) {
        var s = text(n, key);
        return s == null ? null : UUID.fromString(s);
    }

    private static LocalDate date(JsonNode n, String key) {
        var s = text(n, key);
        return s == null ? null : LocalDate.parse(s);
    }

    private static Integer count(JsonNode n, String key) {
        return n.get(key).isNull() ? null : n.get(key).asInt();
    }

    private static BizException badRequest() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }
}

package com.plant.eam.asset.app;

import com.plant.eam.audit.api.*;
import com.plant.eam.audit.spi.TrackedMapper;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** Q-539/540：供普通PUT服务编排的字段追踪；不替代模板、新引用、文件的拥有方校验。 */
@Service
@NoDataScope(reason = "Q-540：固定edit/父WRITE/version行锁与同主体前后复核；只绑定asset自有父行，字段历史经audit API/SPI")
public class EquipmentMasterChangeService {
    private static final List<String> COLUMNS =
            List.of(
                    "name",
                    "class_id",
                    "specialty_code",
                    "domain_code",
                    "manufacturer_id",
                    "model_id",
                    "serial_no",
                    "manufacture_date",
                    "commission_date",
                    "special_equipment",
                    "se_kind_code",
                    "se_catalog_code",
                    "asset_category_code",
                    "fin_asset_no",
                    "design_tag_no",
                    "dynamic_seal_count",
                    "static_seal_count",
                    "remark");
    private final EquipmentMasterReviews reviews;
    private final JdbcTemplate jdbc;
    private final EquipmentStatusWriteGuard guard;
    private final ChangeHistoryApi history;
    private final AuditApi audit;
    private final ObjectMapper mapper;
    private final Clock clock;

    public EquipmentMasterChangeService(
            EquipmentMasterReviews reviews,
            JdbcTemplate jdbc,
            EquipmentStatusWriteGuard guard,
            ChangeHistoryApi history,
            AuditApi audit,
            ObjectMapper mapper,
            Clock clock) {
        this.reviews = reviews;
        this.jdbc = jdbc;
        this.guard = guard;
        this.history = history;
        this.audit = audit;
        this.mapper = mapper;
        this.clock = clock;
    }

    @TrackChanges(
            entityType = "EQUIPMENT",
            docType = "EQUIPMENT",
            fields = {
                "name",
                "class_id",
                "specialty_code",
                "domain_code",
                "manufacturer_id",
                "model_id",
                "serial_no",
                "manufacture_date",
                "commission_date",
                "special_equipment",
                "se_kind_code",
                "se_catalog_code",
                "asset_category_code",
                "fin_asset_no",
                "design_tag_no",
                "dynamic_seal_count",
                "static_seal_count",
                "remark",
                "parameters",
                "version"
            })
    public record State(JsonNode fields, int version) {
        public State {
            fields = fields.deepCopy();
        }

        @Override
        public JsonNode fields() {
            return fields.deepCopy();
        }
    }

    /** 服务器读取完整可维护字段，调用者在同一事务内形成经业务校验的预期值。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public JsonNode fields(UUID id, Integer version) {
        guard.lockForEdit(id, version);
        return project(row(id));
    }

    /** write只写实际业务字段；本组件统一推进父版本/B列并追加字段历史及审计。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public int update(UUID id, Integer version, JsonNode expectedFields, Runnable write) {
        return updateFrom("SINGLE", id, version, expectedFields, write);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    int updateFrom(
            String origin, UUID id, Integer version, JsonNode expectedFields, Runnable write) {
        var locked = guard.lockForEdit(id, version);
        if (expectedFields == null || !expectedFields.isObject() || write == null)
            throw new BizException(CommonErrors.BAD_REQUEST);
        JsonNode original = row(id);
        JsonNode oldFields = project(original);
        var expectedNames = new HashSet<>(COLUMNS);
        expectedNames.add("parameters");
        if (!expectedFields.propertyNames().equals(expectedNames)
                || !expectedFields.path("parameters").isObject()
                || !expectedFields
                        .path("parameters")
                        .propertyNames()
                        .equals(Set.of("attrs", "attr_version_id")))
            throw new BizException(CommonErrors.BAD_REQUEST);
        if (reviews.important(oldFields, expectedFields)) {

            reviews.verify(
                    reviews.change(origin, locked.equipment(), oldFields, expectedFields), true);
        }
        int nextVersion = Math.addExact(version, 1);
        var previous = new State(oldFields, version);
        var next = new State(expectedFields, nextVersion);
        JsonNode protectedBefore = protectedFields(original);
        UUID actor = locked.actorId();
        var at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        history.updateTracked(
                new TrackedMapper<State>() {
                    @Override
                    public State lock(UUID target) {
                        if (!id.equals(target)) throw conflict();
                        requireActor(actor, id, version);
                        if (!original.equals(row(id))) throw conflict();
                        return previous;
                    }

                    @Override
                    public Map<String, Object> fields(State state) {
                        Map<String, Object> result = new LinkedHashMap<>();
                        state.fields()
                                .properties()
                                .forEach(entry -> result.put(entry.getKey(), entry.getValue()));
                        result.put("version", state.version());
                        return Collections.unmodifiableMap(result);
                    }

                    @Override
                    public boolean update(UUID target, State value) {
                        if (!id.equals(target) || value != next) throw conflict();
                        write.run();
                        requireActor(actor, id, version);
                        if (!next.fields().equals(project(row(id)))
                                || !protectedBefore.equals(protectedFields(row(id))))
                            throw conflict();
                        if (jdbc.update(
                                        "update asset.equipment set version=version+1,updated_at=?,updated_by=? where id=? and version=?",
                                        at,
                                        actor,
                                        id,
                                        version)
                                != 1) throw conflict();
                        requireActor(actor, id, nextVersion);
                        return true;
                    }
                },
                id,
                next,
                "WEB",
                null);
        JsonNode frozen = row(id);
        Runnable verify =
                () -> {
                    requireActor(actor, id, nextVersion);
                    if (!frozen.equals(row(id))) throw conflict();
                };
        verify.run();
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth.getPrincipal() instanceof UserPrincipal principal)
                || !actor.equals(principal.userId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "equipment.update",
                        "asset",
                        "EQUIPMENT",
                        id,
                        actor,
                        principal.getUsername(),
                        "设备通用档案修改",
                        Map.of("beforeVersion", version, "version", nextVersion)));
        verify.run();
        if (!TransactionSynchronizationManager.isSynchronizationActive())
            throw new BizException(CommonErrors.ACCESS_DENIED);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw new BizException(CommonErrors.ACCESS_DENIED);
                        verify.run();
                    }
                });
        return nextVersion;
    }

    private void requireActor(UUID actor, UUID id, int version) {
        if (!actor.equals(guard.lockForEdit(id, version).actorId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private JsonNode row(UUID id) {
        var rows =
                jdbc.queryForList(
                        "select to_jsonb(e) from asset.equipment e where id=?", String.class, id);
        if (rows.size() != 1) throw conflict();
        return mapper.readTree(rows.getFirst());
    }

    private ObjectNode project(JsonNode row) {
        var projected = mapper.createObjectNode();
        COLUMNS.forEach(column -> projected.set(column, row.get(column).deepCopy()));
        var parameters = mapper.createObjectNode();
        parameters.set("attrs", row.get("attrs").deepCopy());
        parameters.set("attr_version_id", row.get("attr_version_id").deepCopy());
        projected.set("parameters", parameters);
        return projected;
    }

    private JsonNode protectedFields(JsonNode row) {
        ObjectNode protectedRow = (ObjectNode) row.deepCopy();
        protectedRow.remove(COLUMNS);
        protectedRow.remove(
                List.of(
                        "attrs",
                        "attr_version_id",
                        "updated_at",
                        "updated_by",
                        "version",
                        "sync_seq"));
        return protectedRow;
    }

    private static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }
}

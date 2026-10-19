package com.plant.eam.asset.app;

import com.plant.eam.asset.api.EquipmentBusinessWriteApi;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.Request;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.WriteKind;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-550：来源业务履历摘要，不代替状态/安装/审批/CUSTOM命令。 */
@Service
@NoDataScope(reason = "Q-550：经来源回执及Q-548父锁/实时WRITE/幂等协调，固定绑定写自有设备和事件，提交前完整回读")
public class EquipmentBusinessEventService implements EquipmentBusinessWriteApi {
    // hardcode-ok: B01第9节equipment_event标题、操作者姓名及来源类型/单号的数据库列容量。
    private static final int TITLE_LIMIT = 200, OPERATOR_LIMIT = 50, SOURCE_LIMIT = 40;
    // hardcode-ok: B01 3.4已列外部业务摘要事件骨架；安装/状态/审批/CUSTOM使用专用命令。
    private static final Set<String> TYPES =
            Set.of(
                    "REPAIR",
                    "PART_REPLACE",
                    "PM",
                    "INSPECTION",
                    "MODIFICATION",
                    "OUTSOURCE_OUT",
                    "OUTSOURCE_BACK");
    private static final Set<String> FIELDS =
            Set.of("eventType", "occurredAt", "title", "description", "attrs");
    private final EquipmentBusinessWriteCoordinator coordinator;
    private final JdbcTemplate jdbc;
    private final AuditApi audit;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final EquipmentBusinessStatusService statuses;

    public EquipmentBusinessEventService(
            EquipmentBusinessWriteCoordinator coordinator,
            JdbcTemplate jdbc,
            AuditApi audit,
            Ids ids,
            Clock clock,
            ObjectMapper mapper,
            EquipmentBusinessStatusService statuses) {
        this.coordinator = coordinator;
        this.jdbc = jdbc;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
        this.statuses = statuses;
    }

    @Transactional
    public ChangedStatus setUseStatus(Request request) {
        return statuses.setUseStatus(request);
    }

    @Transactional
    public ChangedStatus setTechStatus(Request request) {
        return statuses.setTechStatus(request);
    }

    @Transactional
    public RecordedEvent recordEvent(Request request) {
        var input = input(request);
        var outcome =
                coordinator.executeAuthorized(request, receipt -> write(request, input, receipt));
        var result = outcome.result();
        if (!request.equipmentId().toString().equals(result.path("equipmentId").asText())
                || !result.path("eventId").isTextual()
                || !result.path("version").isIntegralNumber()
                || result.path("version").asInt(-1) < 0)
            throw new BizException(CommonErrors.INTERNAL_ERROR);
        return new RecordedEvent(
                request.equipmentId(),
                UUID.fromString(result.get("eventId").asText()),
                result.get("version").asInt(),
                outcome.replayed());
    }

    private record Input(
            String type, OffsetDateTime at, String title, String description, JsonNode attrs) {}

    private Input input(Request request) {
        if (request == null
                || request.kind() != WriteKind.EVENT
                || request.payload() == null
                || !request.payload().isObject()) throw bad();
        var p = request.payload();
        if (!FIELDS.containsAll(p.propertyNames())
                || !p.path("eventType").isTextual()
                || !TYPES.contains(p.get("eventType").asText())
                || !p.path("occurredAt").isTextual()
                || !p.path("title").isTextual()
                || p.get("title").asText().isBlank()
                || p.get("title").asText().length() > TITLE_LIMIT) throw bad();
        for (String optional : List.of("description", "attrs")) {
            var value = p.get(optional);
            if (value != null
                    && !value.isNull()
                    && ("attrs".equals(optional) ? !value.isObject() : !value.isTextual()))
                throw bad();
        }
        OffsetDateTime at;
        try {
            at = OffsetDateTime.parse(p.get("occurredAt").asText()).truncatedTo(ChronoUnit.MICROS);
        } catch (java.time.format.DateTimeParseException failure) {
            throw bad();
        }
        return new Input(
                p.get("eventType").asText(),
                at,
                p.get("title").asText(),
                p.hasNonNull("description") ? p.get("description").asText() : null,
                p.hasNonNull("attrs") ? p.get("attrs") : null);
    }

    private JsonNode write(
            Request request, Input input, EquipmentBusinessSourceGuard.Receipt receipt) {
        var source = receipt.authorization();
        if (source.operatorName().length() > OPERATOR_LIMIT
                || (source.docNo() != null && source.docNo().length() > SOURCE_LIMIT)
                || request.docType().length() > SOURCE_LIMIT)
            throw new BizException(CommonErrors.ACCESS_DENIED);
        UUID id = request.equipmentId(), event = ids.newId();
        int previous =
                jdbc.queryForObject(
                        "select version from asset.equipment where id=?", Integer.class, id);
        int next = Math.addExact(previous, 1);
        var position = position(id, input.at());
        UUID location =
                position.isEmpty()
                        ? null
                        : UUID.fromString(position.getFirst().get("location_id").asText());
        var at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        jdbc.update(
                """
            insert into asset.equipment_event(id,created_at,created_by,equipment_id,location_id,event_type,occurred_at,
                title,description,attrs,source_doc_type,source_doc_id,source_doc_no,operator_id,operator_name)
            values(?,?,?,?,?,?,?,?,?,cast(? as jsonb),?,?,?,?,?)
            """,
                event,
                at,
                source.actorId(),
                id,
                location,
                input.type(),
                input.at(),
                input.title(),
                input.description(),
                input.attrs() == null ? null : input.attrs().toString(),
                request.docType(),
                request.docId(),
                source.docNo(),
                source.actorId(),
                source.operatorName());
        if (jdbc.update(
                        "update asset.equipment set updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                        at,
                        source.actorId(),
                        id,
                        previous)
                != 1) throw conflict();
        var frozen = snapshot(id);
        Runnable verify =
                () -> {
                    if (!frozen.equals(snapshot(id)) || !position.equals(position(id, input.at())))
                        throw conflict();
                };
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.equipment.record-business-event",
                                "asset",
                                "EQUIPMENT",
                                id,
                                source.actorId(),
                                source.operatorName(),
                                "记录来源业务设备履历",
                                Map.of(
                                        "eventId",
                                        event,
                                        "sourceDocType",
                                        request.docType(),
                                        "sourceDocId",
                                        request.docId(),
                                        "actionInstanceId",
                                        request.actionInstanceId())))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        verify.run();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw new BizException(CommonErrors.ACCESS_DENIED);
                        verify.run();
                    }
                });
        return mapper.createObjectNode()
                .put("equipmentId", id.toString())
                .put("eventId", event.toString())
                .put("version", next);
    }

    private List<JsonNode> position(UUID id, OffsetDateTime at) {
        var found =
                jdbc.query(
                        "select to_jsonb(h) from asset.install_hist h where equipment_id=? and installed_at<=? and (removed_at is null or removed_at>?) order by id for share",
                        (rs, n) -> mapper.readTree(rs.getString(1)),
                        id,
                        at,
                        at);
        if (found.size() > 1) throw conflict();
        return found;
    }

    private List<List<JsonNode>> snapshot(UUID id) {
        return List.of(
                rows("select to_jsonb(e) from asset.equipment e where id=?", id),
                rows(
                        "select to_jsonb(e) from asset.equipment_event e where equipment_id=? order by id",
                        id),
                rows(
                        "select to_jsonb(h) from asset.install_hist h where equipment_id=? order by id",
                        id),
                rows(
                        "select to_jsonb(s) from asset.equipment_sub_row s where equipment_id=? order by id",
                        id));
    }

    private List<JsonNode> rows(String sql, UUID id) {
        // sql-ok: Q-550仅本类固定SQL，编号参数绑定，不接受外部SQL片段。
        return jdbc.query(sql, (rs, n) -> mapper.readTree(rs.getString(1)), id);
    }

    private BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    private BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }
}

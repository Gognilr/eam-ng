package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.api.EquipmentBusinessWriteApi.ChangedStatus;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-549：来源业务状态写回，不使用手工修改权限或手工同值409语义。 */
@Service
@NoDataScope(reason = "Q-549：Q-547来源授权/设备WRITE及Q-548父锁/幂等协调，固定自有表SQL，审计后及提交前完整冻结")
public class EquipmentBusinessStatusService {
    // hardcode-ok: B01 3.2/主数据标准8.1已列状态骨架；真实来源动作和审批资格由来源拥有方验证。
    private static final Set<String> USE =
            Set.of(
                    "RUNNING",
                    "STANDBY",
                    "UNDER_REPAIR",
                    "OUTSOURCED",
                    "IDLE",
                    "SEALED",
                    "PENDING_SCRAP",
                    "SCRAPPED");
    private static final Set<String> TECH = Set.of("GOOD", "DEFECTIVE", "BAD");
    private static final Set<String> FIELDS = Set.of("status", "reason");
    // hardcode-ok: Q-515/Q-549原因容量及B01 equipment_event来源/姓名列容量。
    private static final int REASON_LIMIT = 300, SOURCE_LIMIT = 40, OPERATOR_LIMIT = 50;
    private final EquipmentBusinessWriteCoordinator coordinator;
    private final JdbcTemplate jdbc;
    private final AuditApi audit;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final ApplicationEventPublisher events;

    public EquipmentBusinessStatusService(
            EquipmentBusinessWriteCoordinator coordinator,
            JdbcTemplate jdbc,
            AuditApi audit,
            Ids ids,
            Clock clock,
            ObjectMapper mapper,
            ApplicationEventPublisher events) {
        this.coordinator = coordinator;
        this.jdbc = jdbc;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
        this.events = events;
    }

    @Transactional
    public ChangedStatus setUseStatus(Request request) {
        return change(request, true);
    }

    @Transactional
    public ChangedStatus setTechStatus(Request request) {
        return change(request, false);
    }

    private ChangedStatus change(Request request, boolean use) {
        if (request == null
                || request.kind() != (use ? WriteKind.USE_STATUS : WriteKind.TECH_STATUS)
                || request.payload() == null
                || !request.payload().isObject()) throw bad();
        var payload = request.payload();
        if (!FIELDS.containsAll(payload.propertyNames())
                || !payload.path("status").isTextual()
                || !(use ? USE : TECH).contains(payload.path("status").asText())
                || !payload.path("reason").isTextual()
                || payload.path("reason").asText().isBlank()
                || payload.path("reason").asText().length() > REASON_LIMIT) throw bad();
        var outcome =
                coordinator.executeAuthorized(request, receipt -> write(request, use, receipt));
        var result = outcome.result();
        if (!request.equipmentId().toString().equals(result.path("equipmentId").asText())
                || !result.path("status").isTextual()
                || !(use ? USE : TECH).contains(result.path("status").asText())
                || !result.path("version").isIntegralNumber()
                || result.path("version").asInt(-1) < 0
                || !result.path("changed").isBoolean())
            throw new BizException(CommonErrors.INTERNAL_ERROR);
        return new ChangedStatus(
                request.equipmentId(),
                result.path("status").asText(),
                result.path("version").asInt(),
                result.path("changed").asBoolean(),
                outcome.replayed());
    }

    private JsonNode write(
            Request request, boolean use, EquipmentBusinessSourceGuard.Receipt receipt) {
        var source = receipt.authorization();
        if (source.operatorName().length() > OPERATOR_LIMIT
                || request.docType().length() > SOURCE_LIMIT
                || (source.docNo() != null && source.docNo().length() > SOURCE_LIMIT))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        UUID id = request.equipmentId();
        var row =
                jdbc.queryForMap(
                        "select use_status,tech_status,version,location_id from asset.equipment where id=?",
                        id);
        String old = (String) row.get(use ? "use_status" : "tech_status");
        String status = request.payload().path("status").asText(),
                reason = request.payload().path("reason").asText();
        int version = ((Number) row.get("version")).intValue();
        boolean changed = !old.equals(status);
        var result =
                mapper.createObjectNode()
                        .put("equipmentId", id.toString())
                        .put("status", status)
                        .put("version", changed ? Math.addExact(version, 1) : version)
                        .put("changed", changed);
        // 规格：负责人Q-549，同值首次动作只由协调器登记回执，不动业务B/S列、履历、审计或事件。
        if (!changed) return result;
        var at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        int updated =
                use
                        ? jdbc.update(
                                "update asset.equipment set use_status=?,updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                                status,
                                at,
                                source.actorId(),
                                id,
                                version)
                        : jdbc.update(
                                "update asset.equipment set tech_status=?,updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                                status,
                                at,
                                source.actorId(),
                                id,
                                version);
        if (updated != 1) throw conflict();
        UUID event = ids.newId();
        var attrs = Map.of("oldStatus", old, "newStatus", status, "reason", reason);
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
                row.get("location_id"),
                use ? "USE_STATUS" : "TECH_STATUS",
                at,
                use ? "业务回写使用状态" : "业务回写技术状况",
                reason,
                mapper.writeValueAsString(attrs),
                request.docType(),
                request.docId(),
                source.docNo(),
                source.actorId(),
                source.operatorName());
        if (use && "EQUIP_CHANGE".equals(request.docType())) {
            recordSealOperation(request, source, at);
        }
        var frozen = snapshot(id);
        Runnable verify =
                () -> {
                    if (!frozen.equals(snapshot(id))) throw conflict();
                };
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                use
                                        ? "asset.equipment.business-use-status"
                                        : "asset.equipment.business-tech-status",
                                "asset",
                                "EQUIPMENT",
                                id,
                                source.actorId(),
                                source.operatorName(),
                                use ? "业务回写使用状态" : "业务回写技术状况",
                                Map.of(
                                        "oldStatus",
                                        old,
                                        "newStatus",
                                        status,
                                        "reason",
                                        reason,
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
        events.publishEvent(
                use
                        ? new EquipmentUseStatusChanged(id, old, status, at)
                        : new EquipmentTechStatusChanged(id, old, status, at));
        verify.run();
        return result;
    }

    private void recordSealOperation(Request request, Authorization source, OffsetDateTime now) {
        // B01 §3.4：使用来源校验已冻结的真实封存/启封动作，不从前端或状态名猜测变动类型。
        var operations =
                jdbc.query(
                        """
                        select source_snapshot->>'change_type' as change_type, executed_at
                        from asset.equipment_change_action
                        where id=? and change_id=? and equipment_id=? and action_code='EXECUTE'
                            and source_snapshot->>'change_type' in ('SEAL', 'UNSEAL')
                        """,
                        (rs, n) ->
                                new SealOperation(
                                        rs.getString("change_type"),
                                        rs.getObject("executed_at", OffsetDateTime.class)),
                        request.actionInstanceId(),
                        request.docId(),
                        request.equipmentId());
        if (operations.isEmpty()) return;
        var operation = operations.getFirst();
        var locations =
                jdbc.query(
                        """
                        select location_id from asset.install_hist
                        where equipment_id=? and installed_at<=? and (removed_at is null or removed_at>?)
                        limit 2 for share
                        """,
                        (rs, n) -> rs.getObject("location_id", UUID.class),
                        request.equipmentId(),
                        operation.executedAt(),
                        operation.executedAt());
        // 历史位置不确定时保持空，不以当前位号代替，也不改变原状态流转资格。
        jdbc.update(
                """
                insert into asset.equipment_event(id,created_at,created_by,equipment_id,location_id,event_type,occurred_at,
                    title,source_doc_type,source_doc_id,source_doc_no,operator_id,operator_name)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,
                ids.newId(),
                now,
                source.actorId(),
                request.equipmentId(),
                locations.size() == 1 ? locations.getFirst() : null,
                operation.type(),
                operation.executedAt(),
                "SEAL".equals(operation.type()) ? "执行设备封存" : "执行设备启封",
                request.docType(),
                request.docId(),
                source.docNo(),
                source.actorId(),
                source.operatorName());
    }

    private record SealOperation(String type, OffsetDateTime executedAt) {}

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
        // sql-ok: Q-549仅接本类固定SQL常量，设备编号参数绑定。
        return jdbc.query(sql, (rs, n) -> mapper.readTree(rs.getString(1)), id);
    }

    private BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    private BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }
}

package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.NumberingApi;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * B01第4/8节：设备变动申请申请人端。创建以设备READ与写后申请WRITE复核；提交/撤销核当前WRITE及版本行锁。
 * Q-575：审批实例启动、审批回调与 EXECUTE 未接入；SCRAP 提交缺少可信状态写回来源，失败关闭。
 */
@Service
@NoDataScope(reason = "Q-575：固定绑定申请id；创建先核设备READ再核申请WRITE，动作核实时WRITE及版本行锁，审计后完整冻结")
public class EquipmentChangeApplyService {
    private static final Set<String> TYPES =
            Set.of("TRANSFER", "REMOVE", "INSTALL", "SEAL", "UNSEAL", "SCRAP");
    private static final Set<String> CANCELLABLE = Set.of("DRAFT", "APPROVED");
    // hardcode-ok: B01 equipment_change.applicant_name varchar(50)。
    private static final int NAME_LIMIT = 50;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final DataScopeChecker access;
    private final NumberingApi numbers;
    private final AuditApi audit;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final EquipmentChangeQueryApi queries;

    public EquipmentChangeApplyService(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            DataScopeChecker access,
            NumberingApi numbers,
            AuditApi audit,
            Ids ids,
            Clock clock,
            ObjectMapper mapper,
            EquipmentChangeQueryApi queries) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.access = access;
        this.numbers = numbers;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
        this.queries = queries;
    }

    @Transactional
    public EquipmentChangeRef create(EquipmentChangeCreateRequest request) {
        var principal = principal();
        UUID actor = principal.userId();
        requireApply(actor);
        if (request == null
                || request.getChangeType() == null
                || !TYPES.contains(request.getChangeType())
                || request.getEquipmentId() == null
                || request.getReason() == null
                || request.getReason().isBlank()) throw bad();
        UUID equipmentId = request.getEquipmentId();
        access.requireRead("EQUIPMENT", equipmentId);
        var equipment = equipment(equipmentId);
        UUID fromLocation = uuid(equipment, "location_id");
        UUID fromOwner = uuid(equipment, "owner_org_id");
        if (fromOwner == null) throw bad();
        String docNo = numbers.next("EQUIP_CHANGE", Map.of());
        if (docNo == null || docNo.isBlank())
            throw new BizException(CommonErrors.INTERNAL_ERROR);
        UUID id = ids.newId();
        var at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        String applicantName = applicantName(principal);
        jdbc.update(
                """
                insert into asset.equipment_change(id,created_at,created_by,updated_at,updated_by,version,
                    doc_no,status,change_type,equipment_id,equipment_code,equipment_name,from_location_id,
                    to_location_id,from_owner_org_id,to_owner_org_id,owner_org_id,specialty_code,domain_code,
                    status_before,status_after,reason,planned_at,applicant_id,applicant_name,applicant_org_id)
                values(?,?,?,?,?,0,?,'DRAFT',?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,
                id,
                at,
                actor,
                at,
                actor,
                docNo,
                request.getChangeType(),
                equipmentId,
                text(equipment, "equip_code"),
                text(equipment, "name"),
                fromLocation,
                request.getToLocationId(),
                fromOwner,
                request.getToOwnerOrgId(),
                fromOwner,
                text(equipment, "specialty_code"),
                text(equipment, "domain_code"),
                text(equipment, "use_status"),
                request.getStatusAfter(),
                request.getReason(),
                request.getPlannedAt(),
                actor,
                applicantName,
                principal.orgUnitId());
        access.requireWrite("EQUIP_CHANGE", id);
        frozenAndVerify(id, "insert");
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.change.create",
                                "asset",
                                "EQUIP_CHANGE",
                                id,
                                actor,
                                principal.getUsername(),
                                "创建设备变动申请",
                                Map.of(
                                        "changeType", request.getChangeType(),
                                        "docNo", docNo,
                                        "status", "DRAFT")))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        verify(id);
        return queries.get(id);
    }

    @Transactional
    public EquipmentChangeRef submit(UUID id, EquipmentChangeActionRequest request) {
        return transition(id, request, "submit");
    }

    @Transactional
    public EquipmentChangeRef cancel(UUID id, EquipmentChangeActionRequest request) {
        return transition(id, request, "cancel");
    }

    private EquipmentChangeRef transition(
            UUID id, EquipmentChangeActionRequest request, String action) {
        var principal = principal();
        UUID actor = principal.userId();
        requireApply(actor);
        if (request == null || request.getVersion() == null) throw bad();
        String reason = request.getReason();
        if ("cancel".equals(action) && (reason == null || reason.isBlank())) throw bad();
        if (id == null) throw missing();
        access.requireWrite("EQUIP_CHANGE", id);
        var rows =
                jdbc.query(
                        "select to_jsonb(c) from asset.equipment_change c where id=? for update",
                        (rs, n) -> mapper.readTree(rs.getString(1)),
                        id);
        if (rows.size() != 1) throw missing();
        var row = rows.getFirst();
        int version = row.path("version").asInt(-1);
        String status = row.path("status").asText();
        String changeType = row.path("change_type").asText();
        if (version != request.getVersion()) throw new BizException(CommonErrors.VERSION_CONFLICT);
        String target;
        if ("submit".equals(action)) {
            if (!"DRAFT".equals(status))
                throw new BizException(AssetErrors.EQUIPMENT_CHANGE_ACTION_INVALID);
            // 规格：B01第4节，SCRAP 提交须把使用状态改为待报废；无可信来源时失败关闭。
            if ("SCRAP".equals(changeType))
                throw new BizException(AssetErrors.EQUIPMENT_CHANGE_SCRAP_STATUS_UNAVAILABLE);
            target = "PENDING_APPROVAL";
        } else {
            if (!CANCELLABLE.contains(status))
                throw new BizException(AssetErrors.EQUIPMENT_CHANGE_ACTION_INVALID);
            target = "CANCELLED";
        }
        var at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        int updated =
                jdbc.update(
                        "update asset.equipment_change set status=?,updated_at=?,updated_by=?,version=version+1 where id=? and version=? and status=?",
                        target,
                        at,
                        actor,
                        id,
                        version,
                        status);
        if (updated != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        var detail = new HashMap<String, Object>();
        detail.put("from", status);
        detail.put("to", target);
        if (reason != null) detail.put("reason", reason);
        frozenAndVerify(id, action);
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.change." + action,
                                "asset",
                                "EQUIP_CHANGE",
                                id,
                                actor,
                                principal.getUsername(),
                                "submit".equals(action) ? "提交设备变动申请" : "撤销设备变动申请",
                                Map.copyOf(detail)))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        verify(id);
        return queries.get(id);
    }

    private void frozenAndVerify(UUID id, String tag) {
        var frozen = rows(id);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly || !frozen.equals(rows(id))) throw conflict();
                    }
                });
    }

    private void verify(UUID id) {
        if (rows(id).isEmpty()) throw conflict();
    }

    private List<JsonNode> rows(UUID id) {
        // sql-ok: Q-575本类固定SQL，申请id参数绑定。
        return jdbc.query(
                "select to_jsonb(c) from asset.equipment_change c where id=?",
                (rs, n) -> mapper.readTree(rs.getString(1)),
                id);
    }

    private JsonNode equipment(UUID id) {
        var rows =
                jdbc.query(
                        "select to_jsonb(e) from asset.equipment e where id=?",
                        (rs, n) -> mapper.readTree(rs.getString(1)),
                        id);
        if (rows.size() != 1) throw missing();
        return rows.getFirst();
    }

    private String applicantName(UserPrincipal principal) {
        var names =
                principal.personId() == null
                        ? List.<String>of()
                        : jdbc.query(
                                "select name from sys.org_person where id=?",
                                (rs, n) -> rs.getString(1),
                                principal.personId());
        String name = names.isEmpty() ? null : names.getFirst();
        if (name == null) name = principal.getUsername();
        if (name == null || name.isBlank() || name.length() > NAME_LIMIT)
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return name;
    }

    private void requireApply(UUID actor) {
        if (!permissions.has(actor, "asset:change:apply")) throw denied();
    }

    private static String text(JsonNode node, String key) {
        return node.path(key).isNull() ? null : node.path(key).asText();
    }

    private static UUID uuid(JsonNode node, String key) {
        String value = text(node, key);
        return value == null ? null : UUID.fromString(value);
    }

    private static UserPrincipal principal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p;
    }

    private static BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private static BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }
}

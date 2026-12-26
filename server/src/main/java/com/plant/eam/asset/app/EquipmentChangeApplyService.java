package com.plant.eam.asset.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.NumberingApi;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.rule.api.*;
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
 * B01第4/5/8节：设备变动申请。创建以设备READ与写后申请WRITE复核；提交核当前WRITE、版本行锁，
 * 并按规则集选定审批流启动审批；撤销核当前WRITE及版本行锁；执行核当前WRITE、版本行锁与执行权限， 写执行时间与状态履历。
 * Q-584/585：报废先核恢复前置条件，来源状态与拆装及申请同事务。
 * Q-580/581：SEAL/UNSEAL经真实来源改设备状态；Q-582：INSTALL/REMOVE/TRANSFER真实拆装及归属；Q-584/585接报废完整恢复链。
 */
@Service
@NoDataScope(reason = "Q-575：固定绑定申请id；创建先核设备READ再核申请WRITE，动作核实时WRITE及版本行锁，审计后完整冻结")
public class EquipmentChangeApplyService {
    private static final Set<String> TYPES =
            Set.of("TRANSFER", "REMOVE", "INSTALL", "SEAL", "UNSEAL", "SCRAP");
    private static final Set<String> CANCELLABLE = Set.of("DRAFT", "APPROVED");
    // 规格：B01第5节，变动申请按 ASSET_CHANGE_FLOW 规则集选定审批流。
    private static final String DOC_TYPE = "EQUIP_CHANGE";
    private static final String RULE_TYPE = "ASSET_CHANGE_FLOW";
    private static final String GATE_CODE = "APPROVAL";
    // hardcode-ok: B01 equipment_change.applicant_name varchar(50)。
    private static final int NAME_LIMIT = 50;
    private final EquipmentScrapLifecycle scraps;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final DataScopeChecker access;
    private final NumberingApi numbers;
    private final AuditApi audit;
    private final RuleEngine rules;
    private final ApprovalService approvals;
    private final StateLogApi stateLogs;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final EquipmentChangeQueryApi queries;
    private final OrgQueryApi organizations;
    private final EquipmentChangeSourceService sources;
    private final EquipmentBusinessWriteApi equipmentWrites;
    private final EquipmentInstallationWriteApi installations;

    public EquipmentChangeApplyService(
            EquipmentScrapLifecycle scraps,
            JdbcTemplate jdbc,
            PermissionApi permissions,
            DataScopeChecker access,
            NumberingApi numbers,
            AuditApi audit,
            RuleEngine rules,
            ApprovalService approvals,
            StateLogApi stateLogs,
            Ids ids,
            Clock clock,
            ObjectMapper mapper,
            EquipmentChangeQueryApi queries,
            OrgQueryApi organizations,
            EquipmentChangeSourceService sources,
            EquipmentBusinessWriteApi equipmentWrites,
            EquipmentInstallationWriteApi installations) {
        this.scraps = scraps;
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.access = access;
        this.numbers = numbers;
        this.audit = audit;
        this.rules = rules;
        this.approvals = approvals;
        this.stateLogs = stateLogs;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
        this.queries = queries;
        this.organizations = organizations;
        this.sources = sources;
        this.equipmentWrites = equipmentWrites;
        this.installations = installations;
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
        if (docNo == null || docNo.isBlank()) throw new BizException(CommonErrors.INTERNAL_ERROR);
        UUID id = ids.newId();
        var at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        String applicantName = applicantName(principal);
        Map<String, UUID> pinned = rules.pin(List.of(RULE_TYPE));
        jdbc.update(
                """
                insert into asset.equipment_change(id,created_at,created_by,updated_at,updated_by,version,
                    doc_no,status,change_type,equipment_id,equipment_code,equipment_name,from_location_id,
                    to_location_id,from_owner_org_id,to_owner_org_id,owner_org_id,specialty_code,domain_code,
                    status_before,status_after,reason,planned_at,applicant_id,applicant_name,applicant_org_id,
                    rule_versions)
                values(?,?,?,?,?,0,?,'DRAFT',?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb)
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
                principal.orgUnitId(),
                json(pinned));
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
                                        "changeType",
                                        request.getChangeType(),
                                        "docNo",
                                        docNo,
                                        "status",
                                        "DRAFT")))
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

    @Transactional
    public EquipmentChangeRef execute(UUID id, EquipmentChangeActionRequest request) {
        if (EquipmentReplacementService.linked(jdbc, id)) {
            access.requireWrite("EQUIP_CHANGE", id);
            throw conflict();
        }
        return transition(id, request, "execute");
    }

    // Q-642 只能在换装命令内调用，提交前仍由双方原有的来源校验保护。
    EquipmentChangeRef executeLeg(UUID id, EquipmentChangeActionRequest request) {
        return transition(id, request, "execute");
    }

    private EquipmentChangeRef transition(
            UUID id, EquipmentChangeActionRequest request, String action) {
        var principal = principal();
        UUID actor = principal.userId();
        if ("execute".equals(action)) requireExecute(actor);
        else requireApply(actor);
        if (request == null || request.getVersion() == null) throw bad();
        String reason = request.getReason();
        if ("cancel".equals(action) && (reason == null || reason.isBlank())) throw bad();
        OffsetDateTime executedAt = request.getExecutedAt();
        if ("execute".equals(action) && executedAt == null) throw bad();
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
            if ("SCRAP".equals(changeType)) scraps.requireReady(row);
            startApproval(id, row, actor);
            if ("SCRAP".equals(changeType)) scraps.submit(row);
            target = "PENDING_APPROVAL";
        } else if ("execute".equals(action)) {
            // 规格：B01第4节，EXECUTE 仅从已批准进入已执行。
            if (!"APPROVED".equals(status))
                throw new BizException(AssetErrors.EQUIPMENT_CHANGE_ACTION_INVALID);
            if (Set.of("SEAL", "UNSEAL").contains(changeType))
                equipmentWrites.setUseStatus(sources.prepare(id, executedAt));
            if (Set.of("INSTALL", "REMOVE", "TRANSFER").contains(changeType)) {
                if (executedAt.toInstant().isAfter(clock.instant()))
                    throw new BizException(AssetErrors.EQUIPMENT_CHANGE_ACTION_INVALID);
                executedAt = executedAt.truncatedTo(ChronoUnit.MICROS);
                installations.execute(sources.prepare(id, executedAt));
            }
            if ("SCRAP".equals(changeType)) {
                scraps.execute(row, executedAt);
                executedAt = executedAt.truncatedTo(ChronoUnit.MICROS);
            }
            target = "DONE";
        } else {
            if (!CANCELLABLE.contains(status))
                throw new BizException(AssetErrors.EQUIPMENT_CHANGE_ACTION_INVALID);
            if ("SCRAP".equals(changeType) && "APPROVED".equals(status))
                scraps.restore(row, "CANCELLED", null, null);
            target = "CANCELLED";
        }
        var at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        int updated =
                jdbc.update(
                        """
                        update asset.equipment_change set
                            status=?,updated_at=?,updated_by=?,executed_at=coalesce(?,executed_at),version=version+1
                        where id=? and version=? and status=?
                        """,
                        target,
                        at,
                        actor,
                        "execute".equals(action) ? executedAt : null,
                        id,
                        version,
                        status);
        if (updated != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        if ("execute".equals(action))
            stateLogs.append(
                    new StateLogEntry(
                            DOC_TYPE,
                            id,
                            status,
                            target,
                            "EXECUTE",
                            false,
                            false,
                            reason,
                            actor,
                            principal.getUsername(),
                            null,
                            at));
        var detail = new HashMap<String, Object>();
        detail.put("from", status);
        detail.put("to", target);
        if (reason != null) detail.put("reason", reason);
        if ("execute".equals(action)) detail.put("executedAt", executedAt.toString());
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
                                label(action),
                                Map.copyOf(detail)))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        verify(id);
        return queries.get(id);
    }

    private void frozenAndVerify(UUID id, String tag) {
        var frozen = rows(id);
        var bindings = approvalBindings(id);
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        UUID actor = principal().userId();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (SecurityContextHolder.getContext().getAuthentication()
                                != authentication) throw denied();
                        if (!actor.equals(principal().userId())) throw denied();
                        if ("execute".equals(tag)) requireExecute(actor);
                        else requireApply(actor);
                        access.requireWrite(DOC_TYPE, id);
                        if (SecurityContextHolder.getContext().getAuthentication()
                                != authentication) throw denied();
                        if (readOnly
                                || !frozen.equals(rows(id))
                                || !bindings.equals(approvalBindings(id))) throw conflict();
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

    private List<JsonNode> approvalBindings(UUID id) {
        return jdbc.query(
                """
                select to_jsonb(b) from asset.equipment_change_approval b where change_id=? order by source_version
                """,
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

    /** 规格：B01第5节，按规则集选定审批流并启动审批。 */
    private void startApproval(UUID id, JsonNode row, UUID actor) {
        Facts facts = changeFacts(row);
        Decision decision =
                rules.evaluateAndLog(RULE_TYPE, readRuleVersion(row), facts, DOC_TYPE, id);
        Object flowCode = decision.outputs().get("flowCode");
        if (!(flowCode instanceof String flow) || flow.isBlank())
            throw new BizException(AssetErrors.EQUIPMENT_CHANGE_FLOW_UNAVAILABLE);
        UUID instance =
                approvals.start(
                        new StartApproval(
                                DOC_TYPE,
                                id,
                                row.path("doc_no").asText(),
                                text(row, "equipment_name"),
                                GATE_CODE,
                                flow,
                                facts.values(),
                                actor));
        if (instance == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        jdbc.update(
                """
                insert into asset.equipment_change_approval(id,change_id,source_version,instance_id,gate_code,created_at,created_by)
                values(?,?,?,?,?,?,?)
                """,
                ids.newId(),
                id,
                row.path("version").asInt(),
                instance,
                GATE_CODE,
                OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS),
                actor);
    }

    private Facts changeFacts(JsonNode row) {
        var equipment = equipment(uuid(row, "equipment_id"));
        var values = new LinkedHashMap<String, Object>();
        values.put("change.type", text(row, "change_type"));
        values.put("equipment.criticality", text(equipment, "criticality"));
        values.put(
                "equipment.specialEquipment", equipment.path("special_equipment").asBoolean(false));
        values.put("equipment.specialtyCode", text(equipment, "specialty_code"));
        values.put("change.fromOwnerOrgId", text(row, "from_owner_org_id"));
        values.put("change.toOwnerOrgId", text(row, "to_owner_org_id"));
        values.put("applicant.orgId", text(row, "applicant_org_id"));
        return new Facts(values);
    }

    private static UUID readRuleVersion(JsonNode row) {
        var node = row.path("rule_versions").path(RULE_TYPE);
        return node.isTextual() ? UUID.fromString(node.asText()) : null;
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new BizException(CommonErrors.INTERNAL_ERROR);
        }
    }

    private String applicantName(UserPrincipal principal) {
        var person =
                principal.personId() == null ? null : organizations.person(principal.personId());
        if (person != null && !principal.personId().equals(person.id())) throw denied();
        String name = person == null ? null : person.name();
        if (name == null) name = principal.getUsername();
        if (name == null || name.isBlank() || name.length() > NAME_LIMIT)
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return name;
    }

    private void requireApply(UUID actor) {
        if (!permissions.has(actor, "asset:change:apply")) throw denied();
    }

    private void requireExecute(UUID actor) {
        if (!permissions.has(actor, "asset:change:execute")) throw denied();
    }

    private static String label(String action) {
        return switch (action) {
            case "submit" -> "提交设备变动申请";
            case "execute" -> "执行设备变动申请";
            default -> "撤销设备变动申请";
        };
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

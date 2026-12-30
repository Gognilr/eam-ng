package com.plant.eam.maint.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.DictionaryApi;
import com.plant.eam.config.api.NumberingApi;
import com.plant.eam.contractor.api.ExecutionDirectory;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.maint.api.WorkOrderClosed;
import com.plant.eam.maint.domain.WorkOrderErrors;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.rule.api.*;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Q-643 维修首段。联网和补传共用同一受理事务，服务端固定规则，资产模块校验当时的安装。 */
@Service
@Transactional
public class WorkOrderService {
    // B04 wo_suspension.reason_code 对应数据库 varchar(32)，与办理原因正文区分。
    private static final int SUSPENSION_REASON_CODE_LENGTH = 32;

    public record FaultReport(
            @NotNull UUID equipmentId,
            @NotNull UUID locationId,
            @NotNull UUID installationId,
            @NotNull OffsetDateTime occurredAt,
            @NotBlank @Size(max = 500) String symptom) {}

    public record RepairRecord(
            @NotBlank @Size(max = 120) String part,
            @NotBlank @Size(max = 120) String mode,
            @NotBlank @Size(max = 500) String cause,
            @NotBlank @Size(max = 500) String measure,
            @NotBlank String repairResult,
            @NotBlank String techStatus,
            @jakarta.validation.Valid FailureChoices.FailurePicks picks) {
        public RepairRecord(
                String part,
                String mode,
                String cause,
                String measure,
                String repairResult,
                String techStatus) {
            this(part, mode, cause, measure, repairResult, techStatus, null);
        }
    }

    public record WorkCommand(
            @NotNull @PositiveOrZero Integer version,
            @Size(max = 500) String reason,
            @Size(max = 500) String symptom,
            String repairMode,
            @PositiveOrZero @Digits(integer = 16, fraction = 2) BigDecimal estCostTotal,
            Boolean needShutdown,
            UUID execOrgId,
            @Positive @Digits(integer = 8, fraction = 2) BigDecimal estimatedHours,
            @jakarta.validation.Valid RepairRecord record,
            UUID execContractorId) {
        public WorkCommand(
                Integer version,
                String reason,
                String symptom,
                String repairMode,
                BigDecimal estCostTotal,
                Boolean needShutdown,
                UUID execOrgId,
                BigDecimal estimatedHours,
                RepairRecord record) {
            this(
                    version,
                    reason,
                    symptom,
                    repairMode,
                    estCostTotal,
                    needShutdown,
                    execOrgId,
                    estimatedHours,
                    record,
                    null);
        }
    }

    public record UnitOption(UUID id, String name) {}

    public record WorkStep(
            String action,
            UUID actor,
            OffsetDateTime at,
            String fromState,
            String toState,
            String reason,
            RepairRecord record,
            UUID completionId) {}

    public record WorkView(
            UUID id,
            String docNo,
            String status,
            int version,
            UUID equipmentId,
            UUID locationId,
            UUID installationId,
            String equipmentCode,
            String tagNo,
            OffsetDateTime occurredAt,
            OffsetDateTime createdAt,
            String symptom,
            UUID applicantId,
            Map<String, UUID> pinned,
            String repairMode,
            BigDecimal estCostTotal,
            Boolean needShutdown,
            UUID execOrgId,
            UUID executorId,
            OffsetDateTime responseDueAt,
            OffsetDateTime finishDueAt,
            List<String> availableActions,
            List<UnitOption> units,
            List<WorkStep> history,
            String blockedReason) {}

    static final List<String> RULES =
            List.of(
                    "MAINT_STAGE",
                    "MAINT_FLOW",
                    "MAINT_DISPATCH",
                    "MAINT_SLA",
                    "MAINT_ACCEPT",
                    "MAINT_REWORK",
                    "MAINT_PROJECT_BOUNDARY");
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Clock clock;
    private final DataScopeChecker access;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final WorkOrderScope ownership;
    private final EquipmentOccurrenceApi occurrences;
    private final EquipmentArchiveApi archive;
    private final RuleEngine rules;
    private final DictionaryApi dictionary;
    private final NumberingApi numbers;
    private final OrgQueryApi org;
    private final NotifyApi notify;
    private final ApprovalService approvals;
    private final AuditApi audit;
    private final WorkExecution execution;
    private final TemporaryRepairs temporary;
    private final CompletionRecords records;
    private final SideMaterialRecords materials;
    private final ApplicationEventPublisher events;
    private final StateLogApi states;

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<com.plant.eam.maint.spi.ShutdownPool>
            pool;

    private final WorkOrigins origins;
    private final FailureChoices choices;
    private final ExecutionDirectory directory;

    public WorkOrderService(
            JdbcTemplate db,
            ObjectMapper json,
            Clock clock,
            DataScopeChecker access,
            PermissionApi permissions,
            UserScopeApi scopes,
            WorkOrderScope ownership,
            EquipmentOccurrenceApi occurrences,
            EquipmentArchiveApi archive,
            RuleEngine rules,
            DictionaryApi dictionary,
            NumberingApi numbers,
            OrgQueryApi org,
            NotifyApi notify,
            ApprovalService approvals,
            AuditApi audit,
            StateLogApi states,
            WorkExecution execution,
            TemporaryRepairs temporary,
            CompletionRecords records,
            SideMaterialRecords materials,
            WorkOrigins origins,
            FailureChoices choices,
            ExecutionDirectory directory,
            ApplicationEventPublisher events) {
        this.origins = origins;
        this.choices = choices;
        this.directory = directory;
        this.events = events;
        this.execution = execution;
        this.temporary = temporary;
        this.records = records;
        this.materials = materials;
        this.approvals = approvals;
        this.audit = audit;
        this.states = states;
        this.db = db;
        this.json = json;
        this.clock = clock;
        this.access = access;
        this.permissions = permissions;
        this.scopes = scopes;
        this.ownership = ownership;
        this.occurrences = occurrences;
        this.archive = archive;
        this.rules = rules;
        this.dictionary = dictionary;
        this.numbers = numbers;
        this.org = org;
        this.notify = notify;
    }

    static BizException missing(String item) {
        return new BizException(WorkOrderErrors.MISSING, item);
    }

    static BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    static BizException stale() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    static BizException absent() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    UserPrincipal principal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal u)
                || u.mustChangePassword()
                || u.personId() == null
                || u.orgUnitId() == null) throw denied();
        return u;
    }

    boolean mayView() {
        var u = principal();
        return may(u, "maint:wo:view")
                && may(u, "asset:equipment:view")
                && may(u, "asset:location:view");
    }

    UserPrincipal actor() {
        var u = principal();
        if (!permissions.has(u.userId(), "maint:wo:view")
                || !permissions.has(u.userId(), "asset:equipment:view")
                || !permissions.has(u.userId(), "asset:location:view")) throw denied();
        return u;
    }

    private boolean may(UserPrincipal u, String code) {
        return permissions.has(u.userId(), code);
    }

    boolean employed(UserPrincipal u, UUID unit) {
        return unit != null
                && org.currentPostOrgUnitIds(u.personId()).contains(unit)
                && "ACTIVE".equals(org.unit(unit).status());
    }

    public WorkView create(FaultReport input) {
        return create(input, "FAULT", "REPORT", null);
    }

    WorkView create(FaultReport input, String type, String source, String requestedPriority) {
        var u = actor();
        if (!may(u, "maint:wo:create") || !employed(u, u.orgUnitId())) throw denied();
        var now = OffsetDateTime.now(clock);
        if (input.occurredAt.isAfter(now) || blank(input.symptom)) throw bad();
        var match = occurrences.require(input.equipmentId, input.locationId, input.occurredAt);
        if (!match.installationId().equals(input.installationId)
                || Set.of("SCRAPPED", "PENDING_SCRAP").contains(match.useStatus())) throw stale();
        var types =
                db.queryForList(
                        "select default_priority,number_rule_code,failure_counted from maint.wo_type where code=? and enabled",
                        type);
        if (types.size() != 1) throw missing("故障类型及编号规则");
        var config = types.getFirst();
        String priority =
                blank(requestedPriority)
                        ? (String) config.get("default_priority")
                        : requestedPriority;
        dictionary.requireEnabledForReference("WO_PRIORITY", priority);
        var pin = rules.pin(RULES);
        if (!pin.keySet().containsAll(RULES)) throw missing("工单规则版本");
        var no = numbers.next((String) config.get("number_rule_code"), Map.of("wo.type", type));
        var id =
                db.queryForObject(
                        """
 insert into maint.work_order(created_at,created_by,updated_at,updated_by,doc_no,status,wo_type_code,priority_code,source_type,applicant_id,applicant_org_id,
 equipment_id,location_id,installation_id,occurred_at,equipment_code,tag_no,owner_org_id,specialty_code,domain_code,pinned,symptom,failure_counted)
 values(?,?,?,?,?,'DRAFT',?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?) returning id
 """,
                        UUID.class,
                        now,
                        u.userId(),
                        now,
                        u.userId(),
                        no,
                        type,
                        priority,
                        source,
                        u.userId(),
                        u.orgUnitId(),
                        input.equipmentId,
                        input.locationId,
                        input.installationId,
                        input.occurredAt,
                        match.code(),
                        match.tagNo(),
                        match.ownerOrgId(),
                        match.specialtyCode(),
                        match.domainCode(),
                        json.writeValueAsString(pin),
                        input.symptom.trim(),
                        config.get("failure_counted"));
        access.requireWrite("WO", id);
        log(id, 0, "create", u, now, null, "DRAFT", input);
        return get(id);
    }

    private void log(
            UUID id,
            int version,
            String action,
            UserPrincipal u,
            OffsetDateTime at,
            String from,
            String to,
            Object details) {
        log(id, version, action, u, at, from, to, details, null);
    }

    private void log(
            UUID id,
            int version,
            String action,
            UserPrincipal u,
            OffsetDateTime at,
            String from,
            String to,
            Object details,
            Boolean pauseStopsClock) {
        db.update(
                "insert into maint.wo_action(wo_id,version,action,actor,acted_at,from_state,to_state,details,pause_stops_clock) values(?,?,?,?,?,?,?,?::jsonb,?)",
                id,
                version,
                action,
                u.userId(),
                at,
                from,
                to,
                json.writeValueAsString(details),
                pauseStopsClock);
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "maint.wo." + action,
                        "maint",
                        "WO",
                        id,
                        u.userId(),
                        u.getUsername(),
                        "工单办理",
                        Map.of("version", version, "status", to)));
        if (!to.equals(from)) {
            var refs =
                    db.queryForObject(
                            "select pinned::text from maint.work_order where id=?",
                            String.class,
                            id);
            boolean bypass =
                    to.equals("PENDING_DISPATCH")
                            && Set.of("submit", "territory-confirm").contains(action);
            states.append(
                    new StateLogEntry(
                            "WO",
                            id,
                            from,
                            to,
                            action,
                            bypass,
                            false,
                            bypass ? "按固定规则跳过评估和审批" : null,
                            u.userId(),
                            u.getUsername(),
                            refs,
                            at));
        }
    }

    record State(
            UUID id,
            int version,
            String status,
            UUID owner,
            UUID applicant,
            UUID device,
            UUID place,
            UUID hist,
            OffsetDateTime occurrence,
            String specialty,
            String priority,
            Map<String, UUID> pins,
            String mode,
            BigDecimal amount,
            Boolean shutdown,
            UUID unit,
            UUID dispatcher,
            UUID worker,
            String type,
            String source) {}

    State load(UUID id, boolean write) {
        if (write) access.requireWrite("WO", id);
        else access.requireRead("WO", id);
        var values =
                db.query(
                        write
                                ? "select * from maint.work_order where id=? for update"
                                : "select * from maint.work_order where id=? for share",
                        (rs, n) ->
                                new State(
                                        id,
                                        rs.getInt("version"),
                                        rs.getString("status"),
                                        rs.getObject("owner_org_id", UUID.class),
                                        rs.getObject("applicant_id", UUID.class),
                                        rs.getObject("equipment_id", UUID.class),
                                        rs.getObject("location_id", UUID.class),
                                        rs.getObject("installation_id", UUID.class),
                                        rs.getObject("occurred_at", OffsetDateTime.class),
                                        rs.getString("specialty_code"),
                                        rs.getString("priority_code"),
                                        json.readValue(
                                                rs.getString("pinned"),
                                                new TypeReference<Map<String, UUID>>() {}),
                                        rs.getString("repair_mode"),
                                        rs.getBigDecimal("est_cost_total"),
                                        rs.getObject("need_shutdown", Boolean.class),
                                        rs.getObject("exec_org_id", UUID.class),
                                        rs.getObject("dispatcher_id", UUID.class),
                                        rs.getObject("executor_id", UUID.class),
                                        rs.getString("wo_type_code"),
                                        rs.getString("source_type")),
                        id);
        if (values.size() != 1) throw absent();
        State row = values.getFirst();
        access.requireRead("EQUIPMENT", row.device);
        access.requireRead("ASSET_LOCATION", row.place);
        if (write) access.requireWrite("WO", id);
        else access.requireRead("WO", id);
        return row;
    }

    private List<UnitOption> units(State row) {
        if ("OUTSOURCE".equals(row.mode)) return List.of();
        return db
                .queryForList(
                        "select org_id from maint.exec_unit where enabled and specialty_code=? order by org_id",
                        UUID.class,
                        row.specialty)
                .stream()
                .map(org::unit)
                .filter(o -> "ACTIVE".equals(o.status()))
                .map(o -> new UnitOption(o.id(), o.name()))
                .toList();
    }

    UUID contractor(UUID id) {
        return db.queryForObject(
                "select exec_contractor_id from maint.work_order where id=?", UUID.class, id);
    }

    private boolean registered(State row) {
        if ("OUTSOURCE".equals(row.mode)) {
            return directory.assigned(
                    row.id, contractor(row.id), row.owner, row.specialty, row.unit);
        }
        return row.unit != null
                && Boolean.TRUE.equals(
                        db.queryForObject(
                                "select exists(select 1 from maint.exec_unit where enabled and org_id=? and specialty_code=?)",
                                Boolean.class,
                                row.unit,
                                row.specialty));
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<
                    com.plant.eam.lifecycle.spi.ProjectTransfer>
            projects;

    private List<String> actions(UserPrincipal u, State row) {
        return actions(u, row, false);
    }

    boolean writable(UserPrincipal u, State row) {
        return scopes.scopeOf(u.userId(), "WO", true)
                .includesDocument(
                        row.id,
                        ownership.scopeOf(row.id).orElseThrow(WorkOrderService::absent),
                        true);
    }

    boolean worker(UserPrincipal u, State row) {
        return u.userId().equals(row.worker)
                && !"OUTSOURCE".equals(row.mode)
                && may(u, "maint:wo:execute")
                && registered(row)
                && employed(u, row.unit);
    }

    private boolean projectSource(State row) {
        return Set.of("FAULT", "SMALL_WORKS").contains(row.type)
                && Set.of("REPORT", "HAZARD").contains(row.source);
    }

    private String projectBoundary(State row) {
        if (!projectSource(row)
                || row.amount == null
                || !Set.of("DRAFT", "PENDING_EVALUATION").contains(row.status)) return "NONE";
        var result = preview(row, "MAINT_PROJECT_BOUNDARY").get("action");
        return result instanceof String code ? code : "UNKNOWN";
    }

    private String projectNotice(State row) {
        return switch (projectBoundary(row)) {
            case "FORCE" -> "预估费用已达到强制立项标准，只能转为工程项目。";
            case "PROMPT" -> "预估费用已达到立项标准，建议转为工程项目。";
            default -> null;
        };
    }

    private WorkCommand pendingEstimate(State r) {
        if (!"PENDING_EVALUATION".equals(r.status) || r.amount == null) return null;
        return db
                .query(
                        """
                select details from maint.wo_action where wo_id=? and version=? and from_state=to_state
                  and to_state='PENDING_EVALUATION' and action='evaluate'
                  and (details->>'version')::integer=version-1 and (details->>'estimatedHours')::numeric>0
                  and details->>'repairMode'=? and (details->>'estCostTotal')::numeric=?
                """,
                        (rs, n) -> json.readValue(rs.getString(1), WorkCommand.class),
                        r.id,
                        r.version,
                        r.mode,
                        r.amount)
                .stream()
                .findFirst()
                .orElse(null);
    }

    List<String> actions(UserPrincipal u, State row, boolean online) {
        var a = new ArrayList<String>();
        var doc = ownership.scopeOf(row.id).orElseThrow(WorkOrderService::absent);
        if (!scopes.scopeOf(u.userId(), "WO", true).includesDocument(row.id, doc, true)) return a;
        boolean own =
                row.applicant.equals(u.userId())
                        && may(u, "maint:wo:create")
                        && employed(u, u.orgUnitId());
        boolean local = may(u, "maint:wo:territory") && employed(u, row.owner);
        boolean expert =
                may(u, "maint:wo:evaluate")
                        && org.specialtyCodes(u.personId()).contains(row.specialty);
        var decision = projectBoundary(row);
        if (u.deviceId() == null
                && expert
                && projectSource(row)
                && Set.of("DRAFT", "PENDING_EVALUATION").contains(row.status)
                && row.amount != null
                && projects != null
                && projects.getIfUnique() != null
                && may(u, "project:project:apply")
                && may(u, "project:project:view")) {
            if ("FORCE".equals(decision)
                    || "PROMPT".equals(decision)
                    || "SMALL_WORKS".equals(row.type)
                            && "PENDING_EVALUATION".equals(row.status)
                            && "NONE".equals(decision)) a.add("to-project");
        }
        switch (row.status) {
            case "DRAFT" -> {
                if (own) {
                    a.add("describe");
                    if (!"FORCE".equals(decision)) a.add("submit");
                }
                if (local) a.add("confirm-shutdown");
                if (expert) a.add("confirm-repair");
            }
            case "PENDING_TERRITORY", "PENDING_EVALUATION" -> {
                if (handoff(row) != null) {
                    if (own) a.add("submit");
                } else if (row.status.equals("PENDING_TERRITORY")) {
                    if (local) a.add("territory-confirm");
                } else if (expert) {
                    a.add("evaluate");
                    a.add("reject");
                    if (u.deviceId() == null
                            && "PROMPT".equals(decision)
                            && pendingEstimate(row) != null) a.add("continue-evaluation");
                    if ("NONE".equals(decision)
                            && pool != null
                            && pool.getIfUnique() != null
                            && "FAULT".equals(row.type)
                            && !"INSP_ANOMALY".equals(row.source)) a.add("to-backlog");
                }
            }
            case "PENDING_DISPATCH" -> {
                if (may(u, "maint:wo:dispatch")) a.add("dispatch");
            }
            case "PENDING_TAKE" -> {
                if (registered(row) && employed(u, row.unit) && may(u, "maint:wo:take")) {
                    a.add("take");
                    a.add("refuse");
                }
            }
            default -> {}
        }
        if (Set.of(
                        "PENDING_TERRITORY",
                        "PENDING_EVALUATION",
                        "PENDING_DISPATCH",
                        "PENDING_TAKE",
                        "PREPARING")
                .contains(row.status)) {
            if (may(u, "maint:wo:return")) a.add("return");
            if (own) a.add("cancel");
        }
        if (Set.of("PENDING_TAKE", "PREPARING").contains(row.status)
                && may(u, "maint:wo:dispatch")
                && units(row).stream().anyMatch(option -> !option.id().equals(row.unit)))
            a.add("reassign");
        boolean worker = worker(u, row);
        execution.offer(row, u, a, worker, local, online);
        // 项目准备不签发作业许可。现场责任模块接入前不允许从工单绕行。
        if ("PROJECT".equals(row.source)) a.removeAll(Set.of("start", "resume"));
        if (a.contains("complete")
                && (u.deviceId() == null || online)
                && may(u, "maint:wo:create")
                && employed(u, u.orgUnitId())
                && temporary.configured(row)) a.add("complete-temporary");
        if (worker && row.status.equals("IN_PROGRESS")) a.add("record-completion");
        if (worker && row.status.equals("IN_PROGRESS") && materials.enabled(u.userId())) {
            a.add("record-side-materials");
            if (materials.canReturn(row)) a.add("record-side-return");
        }
        return List.copyOf(a);
    }

    public WorkView get(UUID id) {
        var u = actor();
        State r = load(id, false);
        var a = actions(u, r);
        var steps =
                db.query(
                        "select a.action,a.actor,a.acted_at,a.from_state,a.to_state,case when a.action='qc' then concat_ws(' · ',a.details->>'kind',a.details->>'title',a.details->>'result',a.details->>'measurement') else a.details->>'reason' end,a.details->>'record',x.completion_id from maint.wo_action a left join maint.wo_execution x on x.wo_id=a.wo_id and x.version=a.version where a.wo_id=? order by a.version",
                        (rs, n) ->
                                new WorkStep(
                                        rs.getString(1),
                                        rs.getObject(2, UUID.class),
                                        rs.getObject(3, OffsetDateTime.class),
                                        rs.getString(4),
                                        rs.getString(5),
                                        rs.getString(6),
                                        rs.getString(7) == null
                                                ? null
                                                : json.readValue(
                                                        rs.getString(7), RepairRecord.class),
                                        rs.getObject(8, UUID.class)),
                        id);
        var options =
                a.contains("dispatch")
                        ? units(r)
                        : a.contains("reassign")
                                ? units(r).stream().filter(o -> !o.id().equals(r.unit)).toList()
                                : List.<UnitOption>of();
        return db.queryForObject(
                "select doc_no,equipment_code,tag_no,created_at,symptom,response_due_at,finish_due_at from maint.work_order where id=?",
                (rs, n) ->
                        new WorkView(
                                id,
                                rs.getString(1),
                                r.status,
                                r.version,
                                r.device,
                                r.place,
                                r.hist,
                                rs.getString(2),
                                rs.getString(3),
                                r.occurrence,
                                rs.getObject(4, OffsetDateTime.class),
                                rs.getString(5),
                                r.applicant,
                                r.pins,
                                r.mode,
                                r.amount,
                                r.shutdown,
                                r.unit,
                                r.worker,
                                rs.getObject(6, OffsetDateTime.class),
                                rs.getObject(7, OffsetDateTime.class),
                                a,
                                options,
                                steps,
                                handoff(r) != null
                                        ? "已完成本轮确认，等待原申请人本人提交审批。"
                                        : projectNotice(r) != null
                                                ? projectNotice(r)
                                                : "OUTSOURCE".equals(r.mode)
                                                                && "PREPARING".equals(r.status)
                                                        ? "驻厂接单已记录，外委开工及许可条件需由责任岗继续办理。"
                                                        : execution.blocked(r, a)),
                id);
    }

    public List<WorkView> list(UUID equipmentId) {
        actor();
        access.requireRead("EQUIPMENT", equipmentId);
        return db
                .queryForList(
                        "select id from maint.work_order where equipment_id=? order by created_at desc,id",
                        UUID.class,
                        equipmentId)
                .stream()
                .filter(id -> access.canRead("WO", id))
                .map(this::get)
                .toList();
    }

    private Facts facts(State r) {
        var asset = archive.get(r.device);
        var facts = new HashMap<String, Object>();
        facts.put("wo.type", r.type);
        facts.put("wo.priority", r.priority);
        facts.put("wo.source", r.source);
        facts.put("wo.ownerOrgId", r.owner);
        facts.put("equipment.specialtyCode", r.specialty);
        facts.put("equipment.specialEquipment", asset.specialEquipment());
        if (asset.criticality() != null) facts.put("equipment.criticality", asset.criticality());
        if (asset.unitId() != null
                && asset.locationId() != null
                && asset.locationId().equals(r.place)) facts.put("location.unitId", asset.unitId());
        if (r.mode != null) facts.put("wo.repairMode", r.mode);
        if (r.amount != null) facts.put("wo.estCostTotal", r.amount);
        if (r.shutdown != null) facts.put("wo.needShutdown", r.shutdown);
        return new Facts(facts);
    }

    private Map<String, Object> evaluate(State r, String name) {
        return rules.evaluateAndLog(name, r.pins.get(name), facts(r), "WO", r.id).outputs();
    }

    Map<String, Object> preview(State r, String name) {
        return rules.evaluate(name, r.pins.get(name), facts(r)).outputs();
    }

    // Q-604 只有能依法停在下一确认岗时才自动送出，跳过两岗不意味着事实齐备。
    boolean readyToSubmit(UUID id) {
        var r = load(id, true);
        var stage = preview(r, "MAINT_STAGE");
        var boundary = preview(r, "MAINT_PROJECT_BOUNDARY").get("action");
        if (!"NONE".equals(boundary)
                && !(projectSource(r) && r.amount != null && "PROMPT".equals(boundary)))
            return false;
        boolean canConfirmShutdown =
                Boolean.TRUE.equals(stage.get("TERRITORY_CONFIRM")) || r.shutdown != null;
        boolean canEvaluate =
                Boolean.TRUE.equals(stage.get("EVALUATION"))
                        || r.amount != null && r.amount.signum() == 0 && "SELF".equals(r.mode);
        return canConfirmShutdown && canEvaluate;
    }

    // Q-654 同阶段的最后一条正式办理原件才是交接依据，不能拿以前的评估跨版本送审。
    private String handoff(State r) {
        if (!"SELF".equals(r.mode)
                || !Set.of("PENDING_TERRITORY", "PENDING_EVALUATION").contains(r.status))
            return null;
        if (!"NONE".equals(projectBoundary(r)) && pendingEstimate(r) != null) return null;
        return db
                .queryForList(
                        """
            select case when a.action='continue-evaluation' then 'evaluate' else a.action end from maint.wo_action a join maint.work_order w on w.id=a.wo_id and w.version=a.version
            where w.id=? and w.version=? and a.actor<>w.applicant_id and a.to_state=w.status and a.from_state=w.status
            and (a.details->>'version')::integer=w.version-1 and
              ((w.status='PENDING_TERRITORY' and a.action='territory-confirm'
                and (a.details->>'needShutdown')::boolean=w.need_shutdown)
              or (w.status='PENDING_EVALUATION' and a.action in ('evaluate','continue-evaluation')
                and a.details->>'repairMode'=w.repair_mode and (a.details->>'estCostTotal')::numeric=w.est_cost_total
                and (a.details->>'estimatedHours')::numeric>0))
            """,
                        String.class,
                        r.id,
                        r.version)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private String route(State r, String action) {
        boolean submittingHandoff = action.equals("submit") && !r.status.equals("DRAFT");
        if (submittingHandoff) {
            action = handoff(r);
            if (action == null || !actor().userId().equals(r.applicant)) throw stale();
        }
        var boundary = evaluate(r, "MAINT_PROJECT_BOUNDARY");
        if ("FORCE".equals(boundary.get("action"))) throw new BizException(WorkOrderErrors.PROJECT);
        if (!"NONE".equals(boundary.get("action"))
                && !(projectSource(r)
                        && r.amount != null
                        && "PROMPT".equals(boundary.get("action")))) throw missing("项目分界需确认");
        var stage = evaluate(r, "MAINT_STAGE");
        for (String key : List.of("TERRITORY_CONFIRM", "EVALUATION", "APPROVAL", "ACCEPTANCE"))
            if (!(stage.get(key) instanceof Boolean)) throw missing(key);
        if (action.equals("submit") && Boolean.TRUE.equals(stage.get("TERRITORY_CONFIRM")))
            return "PENDING_TERRITORY";
        if (!action.equals("evaluate") && Boolean.TRUE.equals(stage.get("EVALUATION")))
            return "PENDING_EVALUATION";
        if (r.amount == null
                || r.mode == null
                || (!"SELF".equals(r.mode)
                        && !("OUTSOURCE".equals(r.mode) && "evaluate".equals(action)))
                || r.shutdown == null) throw missing("请由维修专业岗确认方式及费用、属地生产岗确认停机");
        if (!action.equals("evaluate") && r.amount.signum() != 0) throw missing("非零费用须有正式评估");
        if (Boolean.TRUE.equals(stage.get("APPROVAL"))) {
            if (!actor().userId().equals(r.applicant)) {
                if ("SELF".equals(r.mode)
                        && (action.equals("evaluate") || action.equals("territory-confirm")))
                    return r.status;
                throw missing("审批只能由原申请人发起，当前办理岗不得代提");
            }
            var flow = evaluate(r, "MAINT_FLOW").get("flowCode");
            if (!(flow instanceof String code) || blank(code)) throw missing("审批流程");
            var view = get(r.id);
            var facts = new HashMap<String, Object>();
            facts.put("wo.ownerOrgId", r.owner);
            facts.put("equipment.specialtyCode", r.specialty);
            facts.put("wo.type", r.type);
            facts.put("wo.source", r.source);
            facts.put("wo.repairMode", r.mode);
            facts.put("wo.priority", r.priority);
            facts.put("wo.estCostTotal", r.amount);
            facts.put("wo.needShutdown", r.shutdown);
            var asset = archive.get(r.device);
            if (asset.criticality() != null)
                facts.put("equipment.criticality", asset.criticality());
            facts.put("equipment.specialEquipment", asset.specialEquipment());
            var instance =
                    approvals.start(
                            new StartApproval(
                                    "WO",
                                    r.id,
                                    view.docNo,
                                    "设备工单",
                                    "APPROVAL",
                                    code,
                                    facts,
                                    r.applicant));
            db.update(
                    "insert into maint.wo_approval(wo_id,version,instance_id) values(?,?,?)",
                    r.id,
                    r.version + 1,
                    instance);
            return "PENDING_APPROVAL";
        }
        return "PENDING_DISPATCH";
    }

    private boolean deadlines(State r, OffsetDateTime now) {
        var sla = evaluate(r, "MAINT_SLA");
        if (!(sla.get("responseMin") instanceof Number response) || response.longValue() <= 0)
            throw missing("响应时限");
        if (!(sla.get("pauseStopsClock") instanceof Boolean stops)) throw missing("暂停计时规则");
        var hours = sla.get("completeHours");
        if (hours != null && (!(hours instanceof Number h) || h.longValue() <= 0))
            throw missing("完成时限");
        var reminder = sla.get("remindBeforeMin");
        if (reminder != null
                && (!(reminder instanceof Number lead)
                        || lead.longValue() < 0
                        || lead.longValue() > Integer.MAX_VALUE)) throw missing("临期提醒配置");
        db.update(
                "update maint.work_order set submitted_at=?,response_due_at=?,finish_due_at=?,remind_before_min=? where id=?",
                now,
                now.plusMinutes(response.longValue()),
                hours == null ? null : now.plusHours(((Number) hours).longValue()),
                reminder == null ? null : ((Number) reminder).intValue(),
                r.id);
        return stops;
    }

    boolean matchesCompletionPhoto(UUID id, WorkCommand command, UUID photo) {
        var u = actor();
        var current = load(id, true);
        return current.version() == command.version()
                && actions(u, current).contains("complete")
                && execution.matchesPhoto(current, u, command, photo);
    }

    public List<TemporaryRepairs.FollowUpLink> followUps(UUID id) {
        actor();
        return temporary.links(load(id, false));
    }

    public WorkView completeTemporary(UUID id, TemporaryRepairs.TemporaryCompletion input) {
        var c =
                new WorkCommand(
                        input.version(), null, null, null, null, null, null, null, input.record());
        return apply(id, "complete", c, input, false);
    }

    public WorkView act(UUID id, String action, WorkCommand c) {
        return apply(id, action, c, null, false);
    }

    // 拒单会移除原执行组织。仅回传已写版本，不能靠原组织范围再查详情。
    int actForReceipt(UUID id, String action, WorkCommand command) {
        apply(id, action, command, null, true);
        return command.version() + 1;
    }

    private WorkView apply(
            UUID id,
            String action,
            WorkCommand c,
            TemporaryRepairs.TemporaryCompletion temporaryInput,
            boolean receiptOnly) {
        return apply(id, action, c, temporaryInput, receiptOnly, false);
    }

    void online(
            UUID id,
            String action,
            WorkCommand command,
            TemporaryRepairs.TemporaryCompletion temporary) {
        apply(id, action, command, temporary, true, true);
    }

    private WorkView apply(
            UUID id,
            String action,
            WorkCommand c,
            TemporaryRepairs.TemporaryCompletion temporaryInput,
            boolean receiptOnly,
            boolean online) {
        var u = actor();
        State r = load(id, true);
        if (temporaryInput != null) {
            if (temporaryInput.newFact() != (temporaryInput.factId() == null)
                    || !"TEMPORARY".equals(c.record().repairResult())) throw bad();
        } else if ("complete".equals(action)
                && c.record() != null
                && !"FULL".equals(c.record().repairResult())) throw bad();
        if (c.version != null && action.equals("accept") && execution.replay(r, u, c))
            return get(id);
        if (c.version == null || r.version != c.version) throw stale();
        if (!actions(u, r, online).contains(temporaryInput == null ? action : "complete-temporary"))
            throw new BizException(WorkOrderErrors.STATE);
        var now = OffsetDateTime.now(clock);
        String target = r.status;
        WorkCommand logged = c;
        Boolean pauseStopsClock = null;
        if (Set.of("return", "cancel", "refuse", "reassign").contains(action) && blank(c.reason))
            throw bad();
        if (c.execContractorId != null && !"dispatch".equals(action)) throw bad();
        switch (action) {
            case "to-project" -> {
                if (blank(c.reason)
                        || r.amount == null
                        || !Set.of("NONE", "PROMPT", "FORCE")
                                .contains(evaluate(r, "MAINT_PROJECT_BOUNDARY").get("action")))
                    throw bad();
                UUID project = projects.getObject().receive("WO", id, r.version);
                if (project == null) throw stale();
                db.update(
                        "insert into maint.project_order(wo_id,project_id,source_version,created_at,created_by) values(?,?,?,?,?)",
                        id,
                        project,
                        r.version,
                        now,
                        u.userId());
                target = "CONVERTED";
            }
            case "to-backlog" -> {
                if (blank(c.reason)
                        || c.estimatedHours == null
                        || c.estimatedHours.signum() <= 0
                        || c.estCostTotal == null
                        || c.estCostTotal.signum() < 0) throw bad();
                var facts = new HashMap<>(facts(r).values());
                facts.put("wo.estCostTotal", c.estCostTotal);
                var boundary =
                        rules.evaluateAndLog(
                                        "MAINT_PROJECT_BOUNDARY",
                                        r.pins.get("MAINT_PROJECT_BOUNDARY"),
                                        new Facts(facts),
                                        "WO",
                                        id)
                                .outputs()
                                .get("action");
                if (!"NONE".equals(boundary)) throw missing("请先按本次金额办理正式评估，核对项目分界");
                UUID backlog =
                        pool.getObject()
                                .transfer(
                                        id,
                                        r.device,
                                        c.reason,
                                        r.priority,
                                        c.repairMode,
                                        c.estimatedHours,
                                        c.estCostTotal);
                if (backlog == null
                        || db.update(
                                        "update maint.work_order set backlog_id=? where id=? and backlog_id is null",
                                        backlog,
                                        id)
                                != 1) throw stale();
                target = "CONVERTED";
            }
            case "reject" -> {
                if (blank(c.reason)) throw bad();
                target = "REJECTED";
            }
            case "describe" -> {
                if (blank(c.symptom)) throw bad();
                db.update(
                        "update maint.work_order set symptom=?,repair_mode=null,est_cost_total=null,need_shutdown=null where id=?",
                        c.symptom.trim(),
                        id);
            }
            case "confirm-repair", "evaluate" -> {
                if (action.equals("evaluate")
                        && (c.estimatedHours == null || c.estimatedHours.signum() <= 0))
                    throw bad();
                if ((!"SELF".equals(c.repairMode)
                                && !("evaluate".equals(action) && "OUTSOURCE".equals(c.repairMode)))
                        || c.estCostTotal == null
                        || c.estCostTotal.signum() < 0) throw bad();
                db.update(
                        "update maint.work_order set repair_mode=?,est_cost_total=? where id=?",
                        c.repairMode,
                        c.estCostTotal,
                        id);
                if (action.equals("evaluate")) {
                    var assessed = load(id, true);
                    String decision = projectBoundary(assessed);
                    if ("PROMPT".equals(decision) || "FORCE".equals(decision)) {
                        if (!decision.equals(
                                evaluate(assessed, "MAINT_PROJECT_BOUNDARY").get("action")))
                            throw stale();
                    } else target = route(assessed, action);
                }
            }
            case "continue-evaluation" -> {
                if (blank(c.reason)
                        || !c.equals(
                                new WorkCommand(
                                        c.version, c.reason, null, null, null, null, null, null,
                                        null))) throw bad();
                var prior = pendingEstimate(r);
                if (prior == null || !"PROMPT".equals(projectBoundary(r))) throw stale();
                logged =
                        new WorkCommand(
                                c.version,
                                c.reason,
                                null,
                                prior.repairMode,
                                prior.estCostTotal,
                                null,
                                null,
                                prior.estimatedHours,
                                null);
                target = route(r, "evaluate");
            }
            case "confirm-shutdown", "territory-confirm" -> {
                if (c.needShutdown == null) throw bad();
                db.update(
                        "update maint.work_order set need_shutdown=? where id=?",
                        c.needShutdown,
                        id);
                if (action.equals("territory-confirm")) target = route(load(id, true), action);
            }
            case "submit" -> {
                origins.require(r);
                var installation = occurrences.require(r.device, r.place, r.occurrence);
                if (!installation.installationId().equals(r.hist)
                        || !r.owner.equals(installation.ownerOrgId())
                        || !r.specialty.equals(installation.specialtyCode())
                        || Set.of("SCRAPPED", "PENDING_SCRAP").contains(installation.useStatus()))
                    throw stale();
                dictionary.requireEnabledForReference("WO_PRIORITY", r.priority);
                if (!"DRAFT".equals(r.status)
                        && !c.equals(
                                new WorkCommand(
                                        c.version, null, null, null, null, null, null, null, null)))
                    throw bad();
                target = route(r, action);
                if ("DRAFT".equals(r.status)) pauseStopsClock = deadlines(r, now);
                else if (!"PENDING_APPROVAL".equals(target)) throw stale();
            }
            case "dispatch", "reassign" -> {
                if (action.equals("reassign") && Objects.equals(c.execOrgId, r.unit)) throw stale();
                var recommendation = evaluate(r, "MAINT_DISPATCH");
                var kind = recommendation.get("execUnitKind");
                if ("OUTSOURCE".equals(r.mode)) {
                    if (c.execContractorId == null
                            || c.execOrgId == null
                            || directory.choices(id, r.owner, r.specialty).stream()
                                    .noneMatch(
                                            o ->
                                                    o.id().equals(c.execContractorId)
                                                            && c.execOrgId.equals(o.linkedOrgId())))
                        throw missing("当前可用的驻厂单位及组织映射。无账号外委接单责任待确认");
                } else {
                    if (c.execContractorId != null
                            || c.execOrgId == null
                            || units(r).stream().noneMatch(o -> o.id().equals(c.execOrgId)))
                        throw missing("当前可用的执行单位");
                    if (kind != null && !"ORG".equals(kind)) throw missing("请核对维修方式和单位类别");
                }
                db.update(
                        "update maint.work_order set exec_org_id=?,exec_contractor_id=?,dispatcher_id=?,executor_id=null,taken_at=null where id=?",
                        c.execOrgId,
                        c.execContractorId,
                        u.userId(),
                        id);
                target = "PENDING_TAKE";
            }
            case "take" -> {
                db.update(
                        "update maint.work_order set executor_id=?,taken_at=? where id=?",
                        u.userId(),
                        now,
                        id);
                target = "PREPARING";
            }
            case "refuse", "return" -> {
                db.update(
                        "update maint.work_order set exec_org_id=null,exec_contractor_id=null,executor_id=null,dispatcher_id=null,taken_at=null where id=?",
                        id);
                if (action.equals("refuse")) {
                    target = "PENDING_DISPATCH";
                    notify.publish(
                            new NotifyCommand(
                                    r.dispatcher,
                                    "maint.work-order.refused",
                                    "TODO",
                                    "工单待重新派工",
                                    "请在有权范围内查看待办。",
                                    "WO",
                                    id));
                } else {
                    target = "DRAFT";
                    db.update(
                            "update maint.work_order set repair_mode=null,est_cost_total=null,need_shutdown=null,submitted_at=null,response_due_at=null,finish_due_at=null where id=?",
                            id);
                }
            }
            case "start", "log", "complete", "feedback", "accept", "accept-fail" ->
                    target = execution.perform(r, u, action, c, now, online);
            case "suspend" -> {
                if (blank(c.reason) || c.reason.length() > SUSPENSION_REASON_CODE_LENGTH)
                    throw bad();
                var reason = dictionary.requireEnabledForReference("WO_SUSPEND_REASON", c.reason);
                if (db.update(
                                """
 insert into maint.wo_suspension(created_at,created_by,updated_at,updated_by,wo_id,reason_code,reason_text,started_at,stops_clock,started_version)
 select ?,?,?,?,w.id,?,?,?,a.pause_stops_clock,w.version+1 from maint.work_order w
 join lateral (select pause_stops_clock from maint.wo_action where wo_id=w.id and action='submit' and from_state='DRAFT'
 order by version desc limit 1) a on a.pause_stops_clock is not null where w.id=?
 """,
                                now,
                                u.userId(),
                                now,
                                u.userId(),
                                reason.code(),
                                reason.name(),
                                now,
                                id)
                        != 1) throw missing("提交时的暂停计时规则");
                target = "SUSPENDED";
            }
            case "resume" -> {
                target = execution.perform(r, u, action, c, now, online);
                if (db.update(
                                """
 update maint.wo_suspension set ended_at=?,ended_version=?,updated_at=?,updated_by=?,version=version+1
 where wo_id=? and ended_at is null and started_at<=?
 """,
                                now,
                                r.version + 1,
                                now,
                                u.userId(),
                                id,
                                now)
                        != 1) throw missing("有效暂停区间");
                db.update(
                        """
 update maint.work_order w set finish_due_at=w.finish_due_at+(s.ended_at-s.started_at)
 from maint.wo_suspension s where s.wo_id=w.id and w.id=? and s.ended_version=? and s.stops_clock
 """,
                        id,
                        r.version + 1);
            }
            case "cancel" -> target = "CANCELLED";
            default -> throw bad();
        }
        if (temporaryInput != null) {
            temporary
                    .attach(r, u, temporaryInput, now)
                    .ifPresent(
                            issued ->
                                    log(
                                            issued.order(),
                                            0,
                                            "create",
                                            u,
                                            now,
                                            null,
                                            "DRAFT",
                                            Map.of(
                                                    "source",
                                                    "FOLLOW_UP",
                                                    "origin",
                                                    r.id,
                                                    "fact",
                                                    issued.fact())));
        }
        if (db.update(
                        "update maint.work_order set status=?,updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                        target,
                        now,
                        u.userId(),
                        id,
                        r.version)
                != 1) throw stale();
        log(id, r.version + 1, action, u, now, r.status, target, logged, pauseStopsClock);
        if ("complete".equals(action)) choices.complete(u, r, c.record());
        var event =
                switch (action) {
                    case "submit" -> "DRAFT".equals(r.status) ? "maint.work-order.submitted" : null;
                    case "dispatch", "reassign" -> "maint.work-order.dispatched";
                    case "take" -> "maint.work-order.taken";
                    default -> null;
                };
        if (event != null) {
            var variables = new LinkedHashMap<String, Object>();
            variables.put("ownerOrgId", r.owner);
            var recipient =
                    "take".equals(action) ? r.unit : "submit".equals(action) ? null : c.execOrgId;
            if (recipient != null) variables.put("execOrgId", recipient);
            var eventId =
                    db.queryForObject(
                            "select id from maint.wo_action where wo_id=? and version=?",
                            UUID.class,
                            id,
                            r.version + 1);
            notify.publishEvent(new NotifyEventCommand(eventId, event, variables, "WO", id));
        }
        origins.changed(id, r.version + 1, action);
        if ("CLOSED".equals(target)) events.publishEvent(new WorkOrderClosed(id, r.device, now));
        return receiptOnly ? null : get(id);
    }

    UUID recordFact(State r, UserPrincipal u, String action, Object details, OffsetDateTime now) {
        if (db.update(
                        """
                update maint.work_order set version=version+1,updated_by=?,updated_at=?
                where id=? and version=? and status=?
                """,
                        u.userId(),
                        now,
                        r.id,
                        r.version,
                        r.status)
                != 1) throw stale();
        log(r.id, r.version + 1, action, u, now, r.status, r.status, details);
        origins.changed(r.id, r.version + 1, action);
        return db.queryForObject(
                "select id from maint.wo_action where wo_id=? and version=?",
                UUID.class,
                r.id,
                r.version + 1);
    }

    public CompletionRecords.CompletionLogView logs(UUID id) {
        var u = actor();
        var r = load(id, false);
        if (!actions(u, r).contains("record-completion")) throw absent();
        return records.view(r);
    }

    public WorkView recordCompletion(UUID id, CompletionRecords.CompletionLog input) {
        var u = actor();
        var r = load(id, true);
        if (r.version != input.version()) throw stale();
        if (!actions(u, r).contains("record-completion"))
            throw new BizException(WorkOrderErrors.STATE);
        var now = OffsetDateTime.now(clock);
        if (db.update(
                        "update maint.work_order set version=version+1,updated_by=?,updated_at=? where id=? and version=?",
                        u.userId(),
                        now,
                        id,
                        r.version)
                != 1) throw stale();
        log(id, r.version + 1, "record-completion", u, now, r.status, r.status, input);
        records.save(r, u.userId(), input, now);
        origins.changed(id, r.version + 1, "record-completion");
        return get(id);
    }

    public SideMaterialRecords.SideUsageView materials(UUID id) {
        var u = actor();
        var r = load(id, false);
        if (!actions(u, r).contains("record-side-materials")) throw absent();
        return materials.view(r);
    }

    public WorkView recordUsage(UUID id, SideMaterialRecords.SideUsageLog input) {
        var u = actor();
        var r = load(id, true);
        if (r.version != input.version()) throw stale();
        if (!actions(u, r).contains("record-side-materials"))
            throw new BizException(WorkOrderErrors.STATE);
        var now = OffsetDateTime.now(clock);
        if (db.update(
                        "update maint.work_order set version=version+1,updated_by=?,updated_at=? where id=? and version=?",
                        u.userId(),
                        now,
                        id,
                        r.version)
                != 1) throw stale();
        log(id, r.version + 1, "record-side-materials", u, now, r.status, r.status, input);
        materials.save(r, u.userId(), input, now);
        origins.changed(id, r.version + 1, "record-side-materials");
        return get(id);
    }

    public List<SideMaterialRecords.ReturnChoice> returns(UUID id) {
        var u = actor();
        var r = load(id, false);
        if (!actions(u, r).contains("record-side-return")) throw absent();
        return materials.returnable(r);
    }

    public WorkView recordReturn(UUID id, SideMaterialRecords.SideReturnLog input) {
        var u = actor();
        var r = load(id, true);
        if (r.version != input.version()) throw stale();
        if (!actions(u, r).contains("record-side-return"))
            throw new BizException(WorkOrderErrors.STATE);
        var now = OffsetDateTime.now(clock);
        if (db.update(
                        "update maint.work_order set version=version+1,updated_by=?,updated_at=? where id=? and version=?",
                        u.userId(),
                        now,
                        id,
                        r.version)
                != 1) throw stale();
        log(id, r.version + 1, "record-side-return", u, now, r.status, r.status, input);
        materials.saveReturn(r, u.userId(), input, now);
        origins.changed(id, r.version + 1, "record-side-return");
        return get(id);
    }
}

package com.plant.eam.demo.app;

import com.plant.eam.approval.api.ApprovalService;
import com.plant.eam.approval.api.StartApproval;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.ErrorCode;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.DataScope;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.demo.api.ApproverOption;
import com.plant.eam.demo.api.DemoRequestPage;
import com.plant.eam.demo.api.DemoRequestRow;
import com.plant.eam.demo.api.DemoRequestView;
import com.plant.eam.demo.domain.DemoErrors;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.api.UserOptionRef;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.lifecycle.api.ActionInfo;
import com.plant.eam.lifecycle.api.StateLogApi;
import com.plant.eam.lifecycle.api.StateLogEntry;
import com.plant.eam.lifecycle.api.StateMachineDefinition;
import com.plant.eam.lifecycle.api.StateMachineRunner;
import com.plant.eam.lifecycle.api.StateTransition;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyCommand;
import com.plant.eam.rule.api.Decision;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.RuleEngine;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Profile({"dev", "test"})
public class DemoRequestService {

    private static final String DOC_TYPE = "DEMO_REQ";
    private static final String RULE_TYPE = "DEMO_APPROVAL_FLOW";
    private static final StateMachineDefinition STATE_MACHINE =
            new StateMachineDefinition(
                    DOC_TYPE,
                    Map.of(
                            "DRAFT",
                            List.of(
                                    new StateTransition(
                                            "SUBMIT",
                                            "PENDING_APPROVAL",
                                            "submit",
                                            "提交",
                                            "demo:request:submit",
                                            false)),
                            "PENDING_APPROVAL",
                            List.of(),
                            "APPROVED",
                            List.of()));

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;
    private final CurrentUserApi currentUserApi;
    private final UserQueryApi userQueryApi;
    private final PermissionApi permissionApi;
    private final DataScopeChecker dataScopeChecker;
    private final RuleEngine ruleEngine;
    private final StateMachineRunner stateMachineRunner;
    private final StateLogApi stateLogApi;
    private final ApprovalService approvalService;
    private final FileApi fileApi;
    private final NotifyApi notifyApi;
    private final AuditApi auditApi;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public DemoRequestService(
            JdbcTemplate jdbcTemplate,
            NamedParameterJdbcTemplate namedJdbcTemplate,
            CurrentUserApi currentUserApi,
            UserQueryApi userQueryApi,
            PermissionApi permissionApi,
            DataScopeChecker dataScopeChecker,
            RuleEngine ruleEngine,
            StateMachineRunner stateMachineRunner,
            StateLogApi stateLogApi,
            ApprovalService approvalService,
            FileApi fileApi,
            NotifyApi notifyApi,
            AuditApi auditApi,
            Ids ids,
            Clock clock,
            ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = namedJdbcTemplate;
        this.currentUserApi = currentUserApi;
        this.userQueryApi = userQueryApi;
        this.permissionApi = permissionApi;
        this.dataScopeChecker = dataScopeChecker;
        this.ruleEngine = ruleEngine;
        this.stateMachineRunner = stateMachineRunner;
        this.stateLogApi = stateLogApi;
        this.approvalService = approvalService;
        this.fileApi = fileApi;
        this.notifyApi = notifyApi;
        this.auditApi = auditApi;
        this.ids = ids;
        this.clock = clock;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    @DataScope(docType = DOC_TYPE)
    public DemoRequestPage list(int page, int size, ScopeFilter scopeFilter) {
        validatePage(page, size);
        MapSqlParameterSource parameters =
                new MapSqlParameterSource()
                        .addValue("participantDocIds", scopeFilter.participantDocIdsArray())
                        .addValue("scopeGrantsJson", scopeFilter.scopeGrantsJson())
                        .addValue("pageSize", size)
                        .addValue("offset", Math.multiplyExact((long) (page - 1), size));
        String itemSql =
                "select t.id, t.title, t.owner_org_id, t.status, t.created_at, t.version from demo.demo_request t where (t.id = any(cast(:participantDocIds as uuid[])) or exists (select 1 from jsonb_to_recordset(cast(:scopeGrantsJson as jsonb)) as g(all_organizations boolean, org_ids uuid[], all_specialties boolean, specialty_codes varchar[], all_domains boolean, domain_codes varchar[]) where g.all_organizations or t.owner_org_id = any(g.org_ids))) order by t.created_at desc, t.id limit :pageSize offset :offset";
        String countSql =
                "select count(*) from demo.demo_request t where (t.id = any(cast(:participantDocIds as uuid[])) or exists (select 1 from jsonb_to_recordset(cast(:scopeGrantsJson as jsonb)) as g(all_organizations boolean, org_ids uuid[], all_specialties boolean, specialty_codes varchar[], all_domains boolean, domain_codes varchar[]) where g.all_organizations or t.owner_org_id = any(g.org_ids)))";
        List<DemoRequestRow> items =
                namedJdbcTemplate.query(
                        itemSql,
                        parameters,
                        (rs, rowNum) ->
                                new DemoRequestRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("title"),
                                        rs.getObject("owner_org_id", UUID.class),
                                        rs.getString("status"),
                                        rs.getObject("created_at", OffsetDateTime.class),
                                        rs.getLong("version")));
        Long total = namedJdbcTemplate.queryForObject(countSql, parameters, Long.class);
        return new DemoRequestPage(items, total == null ? 0 : total, page, size);
    }

    @Transactional(readOnly = true)
    public List<ApproverOption> approvers() {
        return userQueryApi.activeUserOptions().stream()
                .filter(user -> permissionApi.has(user.id(), "demo:request:approve"))
                .map(DemoRequestService::approverOption)
                .toList();
    }

    @Transactional
    public DemoRequestView create(CreateCommand command) {
        var result = createDraft(ids.newId(), command, null);
        if (result.error() != null) throw new BizException(result.error());
        return result.view();
    }

    record DraftOrigin(UUID localOpId, Map<String, String> snapshot) {}

    record DraftResult(DemoRequestView view, ErrorCode error) {}

    // P5 §4.1 手机使用本地草稿编号。审批人失效在写入前明确拒绝，写入后的异常交给外层事务回滚。
    @Transactional(propagation = Propagation.MANDATORY)
    DraftResult createDraft(UUID id, CreateCommand command, DraftOrigin origin) {
        CurrentUser current = currentUserApi.current();
        var approver = userQueryApi.user(command.approverUserId());
        if (approver.isEmpty()
                || !approver.get().active()
                || !permissionApi.has(command.approverUserId(), "demo:request:approve")) {
            return new DraftResult(null, DemoErrors.APPROVER_UNAVAILABLE);
        }
        if (current.orgUnitId() == null) {
            throw new BizException(DemoErrors.USER_ORGANIZATION_REQUIRED);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        Map<String, UUID> pinned = ruleEngine.pin(List.of(RULE_TYPE));
        // P4 只串行化同一确认号。不同确认号竞争同一草稿或本机保存号时，由唯一约束裁决。
        int inserted =
                jdbcTemplate.update(
                        """
                insert into demo.demo_request (id, created_at, created_by, updated_at, updated_by, version,
                    title, description, owner_org_id, applicant_user_id, approver_user_id, status,
                    rule_versions, local_op_id, local_snapshot)
                values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, 'DRAFT', ?::jsonb, ?, ?::jsonb)
                on conflict do nothing
                """,
                        id,
                        now,
                        current.id(),
                        now,
                        current.id(),
                        command.title(),
                        command.description(),
                        current.orgUnitId(),
                        current.id(),
                        command.approverUserId(),
                        writeJson(pinned),
                        origin == null ? null : origin.localOpId(),
                        origin == null ? null : writeJson(origin.snapshot()));
        if (inserted == 0) return new DraftResult(null, CommonErrors.VALIDATION_FAILED);
        stateLogApi.append(
                new StateLogEntry(
                        DOC_TYPE,
                        id,
                        null,
                        "DRAFT",
                        "CREATE",
                        false,
                        false,
                        null,
                        current.id(),
                        current.username(),
                        writeJson(pinned),
                        now));
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        "demo.request.create",
                        "demo",
                        DOC_TYPE,
                        id,
                        current.id(),
                        current.username(),
                        "已新建示例单据",
                        Map.of("status", "DRAFT")));
        return new DraftResult(get(id), null);
    }

    @Transactional(readOnly = true)
    public DemoRequestView get(UUID id) {
        dataScopeChecker.requireRead(DOC_TYPE, id);
        RequestRow row = find(id);
        return view(row);
    }

    @Transactional
    public DemoRequestView submit(UUID id, long expectedVersion) {
        CurrentUser current = currentUserApi.current();
        dataScopeChecker.requireWrite(DOC_TYPE, id);
        RequestRow row = findForUpdate(id);
        if (row.version() != expectedVersion) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        StateTransition transition =
                stateMachineRunner.fire(
                        STATE_MACHINE, row.status(), "SUBMIT", Set.copyOf(current.permissions()));
        UUID pinnedVersion = readRuleVersion(row.ruleVersions(), RULE_TYPE);
        Facts facts =
                new Facts(
                        Map.of(
                                "title",
                                row.title(),
                                "ownerOrgId",
                                row.ownerOrgId().toString(),
                                "applicantOrgId",
                                row.ownerOrgId().toString(),
                                "applicantUserId",
                                row.applicantUserId().toString(),
                                "approverUserId",
                                row.approverUserId().toString()));
        Decision decision =
                ruleEngine.evaluateAndLog(RULE_TYPE, pinnedVersion, facts, DOC_TYPE, id);
        Object flowCode = decision.outputs().get("flowCode");
        if (!(flowCode instanceof String selectedFlow)) {
            throw new BizException(DemoErrors.APPROVAL_FLOW_UNAVAILABLE);
        }
        UUID approvalInstanceId =
                approvalService.start(
                        new StartApproval(
                                DOC_TYPE,
                                id,
                                id.toString(),
                                row.title(),
                                "APPROVAL",
                                selectedFlow,
                                facts.values(),
                                current.id()));
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbcTemplate.update(
                        "update demo.demo_request set status = ?, approval_instance_id = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status = 'DRAFT'",
                        transition.targetState(),
                        approvalInstanceId,
                        now,
                        current.id(),
                        id,
                        expectedVersion);
        if (updated != 1) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        stateLogApi.append(
                new StateLogEntry(
                        DOC_TYPE,
                        id,
                        row.status(),
                        transition.targetState(),
                        transition.event(),
                        false,
                        false,
                        null,
                        current.id(),
                        current.username(),
                        writeJson(
                                Map.of(
                                        "versionId", decision.versionId(),
                                        "matchedRowIds", decision.matchedRowIds())),
                        now));
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        "demo.request.submit",
                        "demo",
                        DOC_TYPE,
                        id,
                        current.id(),
                        current.username(),
                        "已提交示例单据",
                        Map.of("flowCode", selectedFlow)));
        notifyApi.publish(
                new NotifyCommand(
                        row.approverUserId(),
                        "demo.request.submitted",
                        "TODO",
                        "有新的示例单据待审批",
                        row.title(),
                        DOC_TYPE,
                        id));
        return view(find(id));
    }

    @Transactional
    public void attach(UUID id, UUID fileId, String category) {
        dataScopeChecker.requireWrite(DOC_TYPE, id);
        RequestRow row = findForUpdate(id);
        if (!"DRAFT".equals(row.status())) {
            throw new BizException(DemoErrors.ATTACHMENT_REQUIRES_DRAFT);
        }
        fileApi.attach(fileId, DOC_TYPE, id, category);
    }

    private DemoRequestView view(RequestRow row) {
        CurrentUser current = currentUserApi.current();
        List<ActionInfo> actions =
                new java.util.ArrayList<>(
                        stateMachineRunner.availableActions(
                                STATE_MACHINE, row.status(), Set.copyOf(current.permissions())));
        if ("DRAFT".equals(row.status()) && current.permissions().contains("demo:request:create")) {
            actions.add(new ActionInfo("attachments", "attachments", "添加附件", false));
        }
        return new DemoRequestView(
                row.id(),
                row.title(),
                row.description(),
                row.ownerOrgId(),
                row.applicantUserId(),
                row.approverUserId(),
                row.status(),
                row.version(),
                row.createdAt(),
                fileApi.forDocument(DOC_TYPE, row.id()),
                stateLogApi.forDocument(DOC_TYPE, row.id()),
                List.copyOf(actions));
    }

    private RequestRow find(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, title, description, owner_org_id, applicant_user_id, approver_user_id, status, version, created_at, rule_versions::text from demo.demo_request where id = ?",
                        (rs, rowNum) ->
                                new RequestRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("title"),
                                        rs.getString("description"),
                                        rs.getObject("owner_org_id", UUID.class),
                                        rs.getObject("applicant_user_id", UUID.class),
                                        rs.getObject("approver_user_id", UUID.class),
                                        rs.getString("status"),
                                        rs.getLong("version"),
                                        rs.getObject("created_at", OffsetDateTime.class),
                                        rs.getString("rule_versions")),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(DemoRequestService::notFound);
    }

    private RequestRow findForUpdate(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, title, description, owner_org_id, applicant_user_id, approver_user_id, status, version, created_at, rule_versions::text from demo.demo_request where id = ? for update",
                        (rs, rowNum) ->
                                new RequestRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("title"),
                                        rs.getString("description"),
                                        rs.getObject("owner_org_id", UUID.class),
                                        rs.getObject("applicant_user_id", UUID.class),
                                        rs.getObject("approver_user_id", UUID.class),
                                        rs.getString("status"),
                                        rs.getLong("version"),
                                        rs.getObject("created_at", OffsetDateTime.class),
                                        rs.getString("rule_versions")),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(DemoRequestService::notFound);
    }

    private UUID readRuleVersion(String json, String typeCode) {
        try {
            return UUID.fromString(objectMapper.readTree(json).path(typeCode).asString());
        } catch (Exception exception) {
            throw new BizException(DemoErrors.PINNED_RULE_VERSION_INVALID);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new BizException(DemoErrors.DOCUMENT_SERIALIZATION_FAILED);
        }
    }

    private static void validatePage(int page, int size) {
        // hardcode-ok: 04-接口设计规范 4.2 规定分页 size 最大 500。
        if (page < 1 || size < 1 || size > 500) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
    }

    private static BizException notFound() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    public record CreateCommand(String title, String description, UUID approverUserId) {}

    private static ApproverOption approverOption(UserOptionRef user) {
        return new ApproverOption(user.id(), user.username(), user.displayName());
    }

    private record RequestRow(
            UUID id,
            String title,
            String description,
            UUID ownerOrgId,
            UUID applicantUserId,
            UUID approverUserId,
            String status,
            long version,
            OffsetDateTime createdAt,
            String ruleVersions) {}
}

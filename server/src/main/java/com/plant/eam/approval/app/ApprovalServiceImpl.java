package com.plant.eam.approval.app;

import com.plant.eam.approval.api.AddSignPosition;
import com.plant.eam.approval.api.ApprovalAdminApi;
import com.plant.eam.approval.api.ApprovalCompleted;
import com.plant.eam.approval.api.ApprovalFlowDefinition;
import com.plant.eam.approval.api.ApprovalFlowNodeDefinition;
import com.plant.eam.approval.api.ApprovalQueryApi;
import com.plant.eam.approval.api.ApprovalResult;
import com.plant.eam.approval.api.ApprovalService;
import com.plant.eam.approval.api.ApprovalStuckTaskView;
import com.plant.eam.approval.api.ApprovalTaskCreated;
import com.plant.eam.approval.api.ApprovalTaskOverdue;
import com.plant.eam.approval.api.ApprovalTaskView;
import com.plant.eam.approval.api.StartApproval;
import com.plant.eam.approval.domain.ApprovalErrors;
import com.plant.eam.approval.infra.engine.ApprovalEnginePort;
import com.plant.eam.approval.infra.engine.EngineInstanceRef;
import com.plant.eam.approval.infra.engine.EngineTaskRef;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.ParticipantApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CredentialVerificationApi;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.api.UserOptionRef;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyCommand;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.PersonRef;
import java.sql.Types;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class ApprovalServiceImpl implements ApprovalService, ApprovalQueryApi, ApprovalAdminApi {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final ApprovalEnginePort enginePort;
    private final ParticipantApi participantApi;
    private final CurrentUserApi currentUserApi;
    private final CredentialVerificationApi credentialVerificationApi;
    private final PermissionApi permissionApi;
    private final UserQueryApi userQueryApi;
    private final OrgQueryApi orgQueryApi;
    private final ApprovalFlowValidator flowValidator;
    private final ApprovalFlowNavigator flowNavigator;
    private final ApproverResolver approverResolver;
    private final ApprovalFailureAudit failureAudit;
    private final NotifyApi notifyApi;
    private final AuditApi auditApi;
    private final ApplicationEventPublisher eventPublisher;
    private final Ids ids;
    private final Clock clock;
    private final ApprovalCompletionProofService completions;

    public ApprovalServiceImpl(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            ApprovalEnginePort enginePort,
            ParticipantApi participantApi,
            CurrentUserApi currentUserApi,
            CredentialVerificationApi credentialVerificationApi,
            PermissionApi permissionApi,
            UserQueryApi userQueryApi,
            OrgQueryApi orgQueryApi,
            ApprovalFlowValidator flowValidator,
            ApprovalFlowNavigator flowNavigator,
            ApproverResolver approverResolver,
            ApprovalFailureAudit failureAudit,
            NotifyApi notifyApi,
            AuditApi auditApi,
            ApplicationEventPublisher eventPublisher,
            Ids ids,
            Clock clock,
            ApprovalCompletionProofService completions) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.enginePort = enginePort;
        this.participantApi = participantApi;
        this.currentUserApi = currentUserApi;
        this.credentialVerificationApi = credentialVerificationApi;
        this.permissionApi = permissionApi;
        this.userQueryApi = userQueryApi;
        this.orgQueryApi = orgQueryApi;
        this.flowValidator = flowValidator;
        this.flowNavigator = flowNavigator;
        this.approverResolver = approverResolver;
        this.failureAudit = failureAudit;
        this.notifyApi = notifyApi;
        this.auditApi = auditApi;
        this.eventPublisher = eventPublisher;
        this.ids = ids;
        this.clock = clock;
        this.completions = completions;
    }

    @Override
    @Transactional
    public UUID start(StartApproval command) {
        CurrentUser operator = currentUserApi.current();
        if (!operator.id().equals(command.applicantUserId())) throw notFound();
        Flow flow =
                jdbcTemplate
                        .query(
                                "select v.id as flow_version_id, v.version_no, v.definition::text from wf.apv_flow f join wf.apv_flow_version v on v.id = f.current_version_id where f.flow_code = ? and f.doc_type = ? and f.gate_code = ? and f.enabled = true and v.status = 'PUBLISHED'",
                                (rs, rowNum) ->
                                        new Flow(
                                                rs.getObject("flow_version_id", UUID.class),
                                                rs.getInt("version_no"),
                                                rs.getString("definition")),
                                command.flowCode(),
                                command.docType(),
                                command.gateCode())
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(ApprovalErrors.FLOW_UNAVAILABLE));
        ApprovalFlowDefinition definition = readDefinition(flow.definition());
        flowValidator.validate(definition);
        Map<String, Object> facts = new LinkedHashMap<>(command.facts());
        ApprovalFlowNodeDefinition entryNode = node(definition, definition.entryNodeCode());
        ApproverResolution resolution =
                resolve(command.docType(), entryNode, facts, command.applicantUserId());
        if (resolution.users().isEmpty()) {
            failureAudit.noApprover(operator, command, entryNode.nodeCode());
            throw new BizException(ApprovalErrors.APPROVER_UNAVAILABLE);
        }
        List<UUID> assigneeIds = resolution.users().stream().map(UserRef::id).toList();
        OffsetDateTime now = OffsetDateTime.now(clock);
        EngineInstanceRef engineInstance =
                enginePort.start(
                        command.flowCode(), command.docId(), operator.id(), assigneeIds, facts);
        List<EngineTaskRef> engineTasks = enginePort.tasks(engineInstance.id());
        if (engineTasks.isEmpty()) {
            throw new BizException(ApprovalErrors.TASK_NOT_CREATED);
        }
        UUID instanceId = ids.newId();
        jdbcTemplate.update(
                "insert into wf.apv_instance (id, created_at, created_by, updated_at, updated_by, version, doc_type, doc_id, doc_no, doc_title, gate_code, flow_code, engine_instance_id, flow_version_id, engine_def_version, status, applicant_user_id, facts, started_at) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'RUNNING', ?, ?::jsonb, ?)",
                instanceId,
                now,
                operator.id(),
                now,
                operator.id(),
                command.docType(),
                command.docId(),
                command.docNo(),
                command.title(),
                command.gateCode(),
                command.flowCode(),
                engineInstance.id(),
                flow.versionId(),
                flow.versionNo(),
                command.applicantUserId(),
                objectMapper.writeValueAsString(facts),
                now);
        synchronizeTasks(
                instanceId,
                command.docType(),
                command.docId(),
                definition,
                engineTasks,
                resolution.delegatedFromUserIds(),
                facts,
                operator,
                now);
        participantApi.add(
                command.docType(), command.docId(), command.applicantUserId(), "APPLICANT");
        writeAction(instanceId, null, null, "SUBMIT", operator, null, null, null, now);
        if (resolution.nodeFallbackUsed()) {
            writeAction(
                    instanceId,
                    null,
                    entryNode.nodeCode(),
                    "FALLBACK",
                    operator,
                    assigneeIds,
                    null,
                    "审批人策略无可用人员，已按后备策略接管",
                    now);
            auditFallback(
                    operator,
                    command.docType(),
                    command.docId(),
                    command.flowCode(),
                    entryNode,
                    assigneeIds);
            if (resolution.administratorFallbackUsed()) {
                notifyAdministratorFallback(
                        assigneeIds, command.docType(), command.docId(), entryNode.nodeCode());
            }
        }
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        "approval.instance.start",
                        "approval",
                        command.docType(),
                        command.docId(),
                        operator.id(),
                        operator.username(),
                        "已启动审批流程",
                        Map.of("flowCode", command.flowCode(), "gateCode", command.gateCode())));
        return instanceId;
    }

    @Override
    @Transactional
    public void approve(UUID taskId, long expectedVersion, String opinion) {
        approve(taskId, expectedVersion, opinion, null);
    }

    @Override
    @Transactional
    public void approve(UUID taskId, long expectedVersion, String opinion, String credential) {
        CurrentUser operator = currentUserApi.current();
        List<TaskRow> rows =
                jdbcTemplate.query(
                        "select t.id, t.instance_id, t.engine_task_id, t.node_code, t.assignee_user_id, t.version, i.doc_type, i.doc_id, i.doc_title, i.gate_code, i.flow_code, i.flow_version_id, i.facts::text, i.applicant_user_id, i.engine_instance_id from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id where t.id = ? and t.status = 'PENDING'",
                        (rs, rowNum) ->
                                new TaskRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("instance_id", UUID.class),
                                        rs.getString("engine_task_id"),
                                        rs.getString("node_code"),
                                        rs.getObject("assignee_user_id", UUID.class),
                                        rs.getLong("version"),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class),
                                        rs.getString("doc_title"),
                                        rs.getString("gate_code"),
                                        rs.getString("flow_code"),
                                        rs.getObject("flow_version_id", UUID.class),
                                        rs.getString("facts"),
                                        rs.getObject("applicant_user_id", UUID.class),
                                        rs.getString("engine_instance_id")),
                        taskId);
        TaskRow task = rows.stream().findFirst().orElseThrow(ApprovalServiceImpl::notFound);
        if (!task.assigneeUserId().equals(operator.id())) {
            throw notFound();
        }
        if (task.version() != expectedVersion) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        ApprovalFlowDefinition definition = flowDefinition(task.flowVersionId());
        ApprovalFlowNodeDefinition currentNode = node(definition, task.nodeCode());
        requireEligibleActor(task, currentNode, operator.id());
        if (Boolean.TRUE.equals(currentNode.signatureRequired())) {
            if (credential == null || credential.isBlank()) {
                throw new BizException(ApprovalErrors.SIGNATURE_CONFIRMATION_REQUIRED);
            }
            if (!credentialVerificationApi.verifyCurrentPassword(credential)) {
                throw new BizException(ApprovalErrors.SIGNATURE_CONFIRMATION_FAILED);
            }
        }
        Map<String, Object> facts = readFacts(task.facts());
        String nextNodeCode = flowNavigator.nextNode(definition, task.nodeCode(), facts);
        List<UUID> nextAssigneeIds = List.of();
        ApproverResolution nextResolution = null;
        ApprovalFlowNodeDefinition nextNode = null;
        if (!"end".equals(nextNodeCode)) {
            nextNode = node(definition, nextNodeCode);
            nextResolution = resolve(task.docType(), nextNode, facts, task.applicantUserId());
            if (nextResolution.users().isEmpty()) {
                failureAudit.noApprover(
                        operator,
                        task.docType(),
                        task.docId(),
                        task.flowCode(),
                        task.gateCode(),
                        nextNode.nodeCode());
                throw new BizException(ApprovalErrors.APPROVER_UNAVAILABLE);
            }
            nextAssigneeIds = nextResolution.users().stream().map(UserRef::id).toList();
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbcTemplate.update(
                        "update wf.apv_task set status = 'DONE', action = 'APPROVE', opinion = ?, done_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status = 'PENDING' and assignee_user_id = ?",
                        opinion,
                        now,
                        now,
                        operator.id(),
                        taskId,
                        expectedVersion,
                        operator.id());
        if (updated != 1) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        EngineInstanceRef engineInstance =
                enginePort.approve(
                        task.engineTaskId(), operator.id(), opinion, nextAssigneeIds, facts);
        List<EngineTaskRef> pendingTasks = enginePort.tasks(task.engineInstanceId());
        synchronizeTasks(
                task.instanceId(),
                task.docType(),
                task.docId(),
                definition,
                pendingTasks,
                nextResolution == null ? Map.of() : nextResolution.delegatedFromUserIds(),
                facts,
                operator,
                now);
        writeAction(
                task.instanceId(),
                taskId,
                task.nodeCode(),
                "APPROVE",
                operator,
                null,
                null,
                opinion,
                now);
        if (nextResolution != null && nextResolution.nodeFallbackUsed()) {
            writeAction(
                    task.instanceId(),
                    null,
                    nextNodeCode,
                    "FALLBACK",
                    operator,
                    nextAssigneeIds,
                    null,
                    "审批人策略无可用人员，已按后备策略接管",
                    now);
            auditFallback(
                    operator,
                    task.docType(),
                    task.docId(),
                    task.flowCode(),
                    nextNode,
                    nextAssigneeIds);
            if (nextResolution.administratorFallbackUsed()) {
                notifyAdministratorFallback(
                        nextAssigneeIds, task.docType(), task.docId(), nextNodeCode);
            }
        }
        if (pendingTasks.isEmpty()) {
            jdbcTemplate.update(
                    "update wf.apv_instance set status = 'APPROVED', ended_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'RUNNING'",
                    now,
                    now,
                    operator.id(),
                    task.instanceId());
            completions.publish(
                    new ApprovalCompleted(
                            task.instanceId(),
                            task.docType(),
                            task.docId(),
                            task.gateCode(),
                            ApprovalResult.APPROVED,
                            opinion));
            notifyApi.publish(
                    new NotifyCommand(
                            task.applicantUserId(),
                            ApprovalCompleted.TYPE,
                            "RESULT",
                            "审批已通过",
                            "请登录系统查看单据状态。",
                            null,
                            null));
        }
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        "approval.task.approve",
                        "approval",
                        task.docType(),
                        task.docId(),
                        operator.id(),
                        operator.username(),
                        "已完成审批任务",
                        Map.of("taskId", taskId, "engineStatus", engineInstance.status())));
    }

    @Override
    @Transactional
    public void reject(UUID taskId, long expectedVersion, String opinion) {
        if (opinion == null || opinion.isBlank())
            throw new BizException(ApprovalErrors.TASK_ACTION_INVALID);
        CurrentUser operator = currentUserApi.current();
        TaskRow task = pendingTask(taskId, expectedVersion, operator.id());
        ApprovalFlowDefinition definition = flowDefinition(task.flowVersionId());
        ApprovalFlowNodeDefinition node = node(definition, task.nodeCode());
        EngineInstanceRef engineInstance =
                enginePort.reject(
                        task.engineTaskId(), operator.id(), opinion, readFacts(task.facts()));
        if (!enginePort.tasks(task.engineInstanceId()).isEmpty()) {
            throw new BizException(ApprovalErrors.TASK_ACTION_INVALID);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        markTaskDone(task, expectedVersion, "REJECT", opinion, operator, now);
        cancelPendingTasks(task.instanceId(), operator.id(), now);
        closeInstance(task, "REJECTED", ApprovalResult.REJECTED, opinion, operator, now);
        writeAction(
                task.instanceId(),
                taskId,
                node.nodeCode(),
                "REJECT",
                operator,
                null,
                null,
                opinion,
                now);
        auditAction(task, taskId, operator, "approval.task.reject", "已驳回审批任务");
    }

    @Override
    @Transactional
    public void returnTo(
            UUID taskId, long expectedVersion, String targetNodeCodeOrApplicant, String opinion) {
        if (opinion == null
                || opinion.isBlank()
                || targetNodeCodeOrApplicant == null
                || targetNodeCodeOrApplicant.isBlank()) {
            throw new BizException(ApprovalErrors.TASK_ACTION_INVALID);
        }
        CurrentUser operator = currentUserApi.current();
        TaskRow task = pendingTask(taskId, expectedVersion, operator.id());
        ApprovalFlowDefinition definition = flowDefinition(task.flowVersionId());
        Map<String, Object> facts = readFacts(task.facts());
        OffsetDateTime now = OffsetDateTime.now(clock);
        if ("APPLICANT".equalsIgnoreCase(targetNodeCodeOrApplicant)) {
            enginePort.terminate(task.engineTaskId(), operator.id(), opinion);
            markTaskDone(task, expectedVersion, "RETURN", opinion, operator, now);
            cancelPendingTasks(task.instanceId(), operator.id(), now);
            closeInstance(task, "RETURNED", ApprovalResult.RETURNED, opinion, operator, now);
            writeAction(
                    task.instanceId(),
                    taskId,
                    task.nodeCode(),
                    "RETURN",
                    operator,
                    List.of(task.applicantUserId()),
                    null,
                    opinion,
                    now);
            auditAction(task, taskId, operator, "approval.task.return", "已退回申请人");
            return;
        }
        ApprovalFlowNodeDefinition targetNode = node(definition, targetNodeCodeOrApplicant);
        boolean visited =
                Boolean.TRUE.equals(
                        jdbcTemplate.queryForObject(
                                "select exists (select 1 from wf.apv_action_log where instance_id = ? and node_code = ? and action = 'APPROVE')",
                                Boolean.class,
                                task.instanceId(),
                                targetNodeCodeOrApplicant));
        if (!visited) throw new BizException(ApprovalErrors.TASK_ACTION_INVALID);
        ApproverResolution resolution =
                resolve(task.docType(), targetNode, facts, task.applicantUserId());
        if (resolution.users().isEmpty()) {
            failureAudit.noApprover(
                    operator,
                    task.docType(),
                    task.docId(),
                    task.flowCode(),
                    task.gateCode(),
                    targetNode.nodeCode());
            throw new BizException(ApprovalErrors.APPROVER_UNAVAILABLE);
        }
        List<UUID> targetUserIds = resolution.users().stream().map(UserRef::id).toList();
        enginePort.returnTo(
                task.engineTaskId(),
                operator.id(),
                targetNodeCodeOrApplicant,
                opinion,
                targetUserIds,
                facts);
        if (resolution.nodeFallbackUsed()) {
            writeAction(
                    task.instanceId(),
                    null,
                    targetNode.nodeCode(),
                    "FALLBACK",
                    operator,
                    targetUserIds,
                    targetNode.nodeCode(),
                    "审批人策略无可用人员，退回节点已按后备策略接管",
                    now);
            auditFallback(
                    operator,
                    task.docType(),
                    task.docId(),
                    task.flowCode(),
                    targetNode,
                    targetUserIds);
            if (resolution.administratorFallbackUsed()) {
                notifyAdministratorFallback(
                        targetUserIds, task.docType(), task.docId(), targetNode.nodeCode());
            }
        }
        markTaskDone(task, expectedVersion, "RETURN", opinion, operator, now);
        synchronizeTasks(
                task.instanceId(),
                task.docType(),
                task.docId(),
                definition,
                enginePort.tasks(task.engineInstanceId()),
                resolution.delegatedFromUserIds(),
                facts,
                operator,
                now);
        writeAction(
                task.instanceId(),
                taskId,
                task.nodeCode(),
                "RETURN",
                operator,
                targetUserIds,
                targetNodeCodeOrApplicant,
                opinion,
                now);
        auditAction(task, taskId, operator, "approval.task.return", "已退回历史审批节点");
    }

    @Override
    @Transactional
    public void transfer(UUID taskId, long expectedVersion, UUID toUserId, String opinion) {
        if (toUserId == null || opinion == null || opinion.isBlank()) {
            throw new BizException(ApprovalErrors.TASK_ACTION_INVALID);
        }
        CurrentUser operator = currentUserApi.current();
        TaskRow task = pendingTask(taskId, expectedVersion, operator.id());
        ApprovalFlowDefinition definition = flowDefinition(task.flowVersionId());
        ApprovalFlowNodeDefinition node = node(definition, task.nodeCode());
        if (excluded(task, node, toUserId)
                || !node.allowTransfer()
                || userQueryApi.user(toUserId).filter(UserRef::active).isEmpty()) {
            throw new BizException(ApprovalErrors.TASK_ACTION_INVALID);
        }
        enginePort.transfer(task.engineTaskId(), operator.id(), toUserId, opinion);
        OffsetDateTime now = OffsetDateTime.now(clock);
        int changed =
                jdbcTemplate.update(
                        "update wf.apv_task set status = 'TRANSFERRED', action = 'TRANSFER', opinion = ?, done_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status = 'PENDING' and assignee_user_id = ?",
                        opinion,
                        now,
                        now,
                        operator.id(),
                        taskId,
                        expectedVersion,
                        operator.id());
        if (changed != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        synchronizeTasks(
                task.instanceId(),
                task.docType(),
                task.docId(),
                definition,
                enginePort.tasks(task.engineInstanceId()),
                Map.of(),
                readFacts(task.facts()),
                operator,
                now);
        writeAction(
                task.instanceId(),
                taskId,
                task.nodeCode(),
                "TRANSFER",
                operator,
                List.of(toUserId),
                null,
                opinion,
                now);
        auditAction(task, taskId, operator, "approval.task.transfer", "已转办审批任务");
    }

    @Override
    @Transactional
    public void addSign(
            UUID taskId,
            long expectedVersion,
            List<UUID> userIds,
            AddSignPosition position,
            String opinion) {
        if (userIds == null
                || userIds.isEmpty()
                || position == null
                || opinion == null
                || opinion.isBlank()
                || userIds.stream().distinct().count() != userIds.size()) {
            throw new BizException(ApprovalErrors.TASK_ACTION_INVALID);
        }
        CurrentUser operator = currentUserApi.current();
        TaskRow task = pendingTask(taskId, expectedVersion, operator.id());
        ApprovalFlowDefinition definition = flowDefinition(task.flowVersionId());
        ApprovalFlowNodeDefinition node = node(definition, task.nodeCode());
        if (userIds.stream().anyMatch(id -> excluded(task, node, id))
                || !node.allowAddSign()
                || userIds.stream()
                        .anyMatch(
                                userId ->
                                        userQueryApi
                                                .user(userId)
                                                .filter(UserRef::active)
                                                .isEmpty())) {
            throw new BizException(ApprovalErrors.TASK_ACTION_INVALID);
        }
        enginePort.addSign(
                task.engineTaskId(),
                operator.id(),
                userIds,
                position == AddSignPosition.BEFORE,
                opinion);
        OffsetDateTime now = OffsetDateTime.now(clock);
        synchronizeTasks(
                task.instanceId(),
                task.docType(),
                task.docId(),
                definition,
                enginePort.tasks(task.engineInstanceId()),
                Map.of(),
                readFacts(task.facts()),
                operator,
                now);
        writeAction(
                task.instanceId(),
                taskId,
                task.nodeCode(),
                "ADD_SIGN",
                operator,
                userIds,
                position.name(),
                opinion,
                now);
        auditAction(task, taskId, operator, "approval.task.add-sign", "已为审批节点加签");
    }

    @Override
    @Transactional
    public void withdraw(UUID instanceId) {
        CurrentUser operator = currentUserApi.current();
        InstanceActionRow instance = activeInstance(instanceId);
        if (!instance.applicantUserId().equals(operator.id())) throw notFound();
        boolean alreadyProcessed =
                Boolean.TRUE.equals(
                        jdbcTemplate.queryForObject(
                                "select exists (select 1 from wf.apv_action_log where instance_id = ? and action in ('APPROVE', 'REJECT', 'RETURN'))",
                                Boolean.class,
                                instanceId));
        if (alreadyProcessed) throw new BizException(ApprovalErrors.TASK_ACTION_INVALID);
        OffsetDateTime now = OffsetDateTime.now(clock);
        enginePort.revoke(instance.engineInstanceId(), operator.id(), "申请人撤回");
        cancelPendingTasks(instanceId, operator.id(), now);
        jdbcTemplate.update(
                "update wf.apv_instance set status = 'WITHDRAWN', ended_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'RUNNING'",
                now,
                now,
                operator.id(),
                instanceId);
        writeAction(instanceId, null, null, "WITHDRAW", operator, null, null, "申请人撤回", now);
        publishCompletion(instance, ApprovalResult.WITHDRAWN, "申请人撤回");
        audit(instance, operator, "approval.instance.withdraw", "申请人已撤回审批");
    }

    @Override
    @Transactional
    public void cancel(String docType, UUID docId, String reason) {
        if (reason == null || reason.isBlank())
            throw new BizException(ApprovalErrors.TASK_ACTION_INVALID);
        CurrentUser operator = currentUserApi.current();
        List<InstanceActionRow> running =
                jdbcTemplate.query(
                        "select id, doc_type, doc_id, doc_title, gate_code, flow_code, engine_instance_id, applicant_user_id from wf.apv_instance where doc_type = ? and doc_id = ? and status = 'RUNNING' for update",
                        (rs, rowNum) ->
                                new InstanceActionRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class),
                                        rs.getString("doc_title"),
                                        rs.getString("gate_code"),
                                        rs.getString("flow_code"),
                                        rs.getString("engine_instance_id"),
                                        rs.getObject("applicant_user_id", UUID.class)),
                        docType,
                        docId);
        OffsetDateTime now = OffsetDateTime.now(clock);
        for (InstanceActionRow instance : running) {
            enginePort.revoke(instance.engineInstanceId(), operator.id(), reason);
            cancelPendingTasks(instance.id(), operator.id(), now);
            jdbcTemplate.update(
                    "update wf.apv_instance set status = 'CANCELLED', ended_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'RUNNING'",
                    now,
                    now,
                    operator.id(),
                    instance.id());
            writeAction(instance.id(), null, null, "CANCEL", operator, null, null, reason, now);
            audit(instance, operator, "approval.instance.cancel", "审批已随单据作废而终止");
        }
    }

    @Override
    @Transactional
    public void urge(UUID instanceId) {
        CurrentUser operator = currentUserApi.current();
        InstanceActionRow instance = activeInstance(instanceId);
        if (!instance.applicantUserId().equals(operator.id())) throw notFound();
        OffsetDateTime now = OffsetDateTime.now(clock);
        Integer recent =
                jdbcTemplate.queryForObject(
                        "select count(*) from wf.apv_action_log where instance_id = ? and action = 'URGE' and occurred_at > ?",
                        Integer.class,
                        instanceId,
                        now.minusHours(1));
        if (recent != null && recent > 0)
            throw new BizException(ApprovalErrors.TASK_ACTION_INVALID);
        List<UUID> recipients =
                jdbcTemplate.query(
                        "select distinct assignee_user_id from wf.apv_task where instance_id = ? and status = 'PENDING' order by assignee_user_id",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        instanceId);
        writeAction(instanceId, null, null, "URGE", operator, recipients, null, "申请人催办", now);
        recipients.forEach(
                userId ->
                        notifyApi.publish(
                                new NotifyCommand(
                                        userId,
                                        "approval.instance.urged",
                                        "TODO",
                                        "审批申请人已催办",
                                        "请登录系统查看待处理审批。",
                                        null,
                                        null)));
        audit(instance, operator, "approval.instance.urge", "申请人已催办审批");
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApprovalTaskView> todo(UUID userId) {
        CurrentUser current = currentUserApi.current();
        if (!current.id().equals(userId)) {
            throw notFound();
        }
        return jdbcTemplate.query(
                "select t.id, t.instance_id, i.doc_type, i.doc_id, i.doc_title, t.node_code, t.node_name, t.created_at, t.version, t.status, t.due_at, t.done_at, t.delegated_from_user_id, i.applicant_user_id, t.assignee_user_id, v.definition::text as flow_definition from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id left join wf.apv_flow_version v on v.id = i.flow_version_id where t.assignee_user_id = ? and t.status = 'PENDING' order by t.created_at desc",
                this::taskView,
                userId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApprovalTaskView> done(UUID userId) {
        CurrentUser current = currentUserApi.current();
        if (!current.id().equals(userId)) throw notFound();
        return jdbcTemplate.query(
                "select t.id, t.instance_id, i.doc_type, i.doc_id, i.doc_title, t.node_code, t.node_name, t.created_at, t.version, t.status, t.due_at, t.done_at, t.delegated_from_user_id, i.applicant_user_id, t.assignee_user_id, v.definition::text as flow_definition from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id left join wf.apv_flow_version v on v.id = i.flow_version_id where t.assignee_user_id = ? and t.status in ('DONE', 'TRANSFERRED') order by t.done_at desc nulls last, t.created_at desc",
                this::taskView,
                userId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.plant.eam.approval.api.ApprovalCcView> cc(UUID userId) {
        CurrentUser current = currentUserApi.current();
        if (!current.id().equals(userId)) throw notFound();
        return jdbcTemplate.query(
                "select c.id, c.instance_id, i.doc_type, i.doc_id, i.doc_title, c.created_at, c.read_at from wf.apv_cc c join wf.apv_instance i on i.id = c.instance_id where c.user_id = ? order by c.created_at desc",
                (rs, rowNum) ->
                        new com.plant.eam.approval.api.ApprovalCcView(
                                rs.getObject("id", UUID.class),
                                rs.getObject("instance_id", UUID.class),
                                rs.getString("doc_type"),
                                rs.getObject("doc_id", UUID.class),
                                rs.getString("doc_title"),
                                rs.getObject("created_at", OffsetDateTime.class),
                                rs.getObject("read_at", OffsetDateTime.class)),
                userId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserOptionRef> userOptions() {
        CurrentUser operator = currentUserApi.current();
        if (!permissionApi.has(operator.id(), "sys:flow:view")) {
            throw new AccessDeniedException("缺少审批流查看权限");
        }
        return userQueryApi.activeUserOptions();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApprovalStuckTaskView> stuckTasks() {
        CurrentUser operator = currentUserApi.current();
        if (!permissionApi.has(operator.id(), "sys:flow:edit")) {
            throw new AccessDeniedException("缺少审批流查看权限");
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        var pending =
                jdbcTemplate.query(
                        "select t.id, t.version, t.instance_id, i.doc_type, i.doc_id, i.doc_title, t.node_name, t.assignee_user_id, t.due_at, t.created_at from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id where t.status = 'PENDING' order by t.due_at nulls first, t.created_at, t.id",
                        (rs, n) ->
                                new ApprovalStuckTaskView(
                                        rs.getObject("id", UUID.class),
                                        rs.getLong("version"),
                                        rs.getObject("instance_id", UUID.class),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class),
                                        rs.getString("doc_title"),
                                        rs.getString("node_name"),
                                        rs.getObject("assignee_user_id", UUID.class),
                                        null,
                                        rs.getObject("due_at", OffsetDateTime.class),
                                        rs.getObject("created_at", OffsetDateTime.class)));
        Set<UUID> active =
                userQueryApi.activeAccountIds(
                        pending.stream()
                                .map(ApprovalStuckTaskView::assigneeUserId)
                                .filter(java.util.Objects::nonNull)
                                .collect(java.util.stream.Collectors.toSet()));
        List<ApprovalStuckTaskView> result = new ArrayList<>();
        for (var task : pending) {
            boolean missing =
                    task.assigneeUserId() == null || !active.contains(task.assigneeUserId());
            if (!missing && (task.dueAt() == null || task.dueAt().isAfter(now))) continue;
            result.add(
                    new ApprovalStuckTaskView(
                            task.taskId(),
                            task.version(),
                            task.instanceId(),
                            task.docType(),
                            task.docId(),
                            task.docTitle(),
                            task.nodeName(),
                            task.assigneeUserId(),
                            missing ? "办理人不存在或已停用" : "超过处理时限",
                            task.dueAt(),
                            task.createdAt()));
        }
        return List.copyOf(result);
    }

    @Transactional
    public void publishOverdueTasks() {
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.query(
                "select t.id, t.instance_id, i.doc_type, i.doc_id, t.assignee_user_id, t.due_at from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id where t.status = 'PENDING' and t.due_at is not null and t.due_at <= ? order by t.due_at, t.id",
                (org.springframework.jdbc.core.RowCallbackHandler)
                        rs ->
                                eventPublisher.publishEvent(
                                        new ApprovalTaskOverdue(
                                                rs.getObject("id", UUID.class),
                                                rs.getObject("instance_id", UUID.class),
                                                rs.getString("doc_type"),
                                                rs.getObject("doc_id", UUID.class),
                                                rs.getObject("assignee_user_id", UUID.class),
                                                rs.getObject("due_at", OffsetDateTime.class))),
                now);
    }

    @Transactional
    public void expireDelegations() {
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<UUID> expired =
                jdbcTemplate.query(
                        "select id from wf.apv_delegation where status = 'ACTIVE' and end_at <= ? order by end_at, id for update",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        now);
        for (UUID delegationId : expired) {
            int changed =
                    jdbcTemplate.update(
                            "update wf.apv_delegation set status = 'EXPIRED', updated_at = ?, version = version + 1 where id = ? and status = 'ACTIVE' and end_at <= ?",
                            now,
                            delegationId,
                            now);
            if (changed == 1) {
                auditApi.log(
                        new AuditCommand(
                                "SYSTEM",
                                "approval.delegation.expire",
                                "approval",
                                "APPROVAL_DELEGATION",
                                delegationId,
                                null,
                                null,
                                "审批委托已到期",
                                Map.of("delegationId", delegationId)));
            }
        }
    }

    @Override
    @Transactional
    public void reassign(UUID taskId, long expectedVersion, UUID toUserId, String reason) {
        CurrentUser operator = currentUserApi.current();
        if (!permissionApi.has(operator.id(), "sys:flow:admin")) {
            throw new AccessDeniedException("缺少审批流管理员权限");
        }
        if (taskId == null
                || toUserId == null
                || reason == null
                || reason.isBlank()
                || userQueryApi.user(toUserId).filter(UserRef::active).isEmpty()) {
            throw new BizException(ApprovalErrors.ADMIN_REASSIGN_INVALID);
        }
        TaskRow task = pendingTaskForAdmin(taskId, expectedVersion);
        if (excluded(task, node(flowDefinition(task.flowVersionId()), task.nodeCode()), toUserId))
            throw new BizException(ApprovalErrors.ADMIN_REASSIGN_INVALID);
        OffsetDateTime now = OffsetDateTime.now(clock);
        enginePort.transfer(task.engineTaskId(), task.assigneeUserId(), toUserId, reason);
        int changed =
                jdbcTemplate.update(
                        "update wf.apv_task set status = 'TRANSFERRED', action = 'ADMIN_REASSIGN', opinion = ?, done_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status = 'PENDING'",
                        reason,
                        now,
                        now,
                        operator.id(),
                        taskId,
                        expectedVersion);
        if (changed != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        synchronizeTasks(
                task.instanceId(),
                task.docType(),
                task.docId(),
                flowDefinition(task.flowVersionId()),
                enginePort.tasks(task.engineInstanceId()),
                Map.of(),
                readFacts(task.facts()),
                operator,
                now);
        writeAction(
                task.instanceId(),
                taskId,
                task.nodeCode(),
                "ADMIN_REASSIGN",
                operator,
                List.of(toUserId),
                null,
                reason,
                now);
        auditAction(task, taskId, operator, "approval.admin.reassign", "管理员改派审批任务");
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<com.plant.eam.approval.api.ApprovalInstanceView> current(
            String docType, UUID docId, String gateCode) {
        CurrentUser current = currentUserApi.current();
        List<UUID> instances =
                jdbcTemplate.query(
                        "select id from wf.apv_instance where doc_type = ? and doc_id = ? and gate_code = ? order by started_at desc",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        docType,
                        docId,
                        gateCode);
        return instances.stream()
                .filter(id -> canReadInstance(id, current.id()))
                .findFirst()
                .map(this::instance);
    }

    @Override
    @Transactional(readOnly = true)
    public com.plant.eam.approval.api.ApprovalInstanceView instance(UUID instanceId) {
        CurrentUser current = currentUserApi.current();
        if (!canReadInstance(instanceId, current.id())) throw notFound();
        InstanceRow instance =
                jdbcTemplate
                        .query(
                                "select i.id, i.doc_type, i.doc_id, i.doc_no, i.doc_title, i.gate_code, i.flow_code, v.version_no, i.status, i.applicant_user_id, i.started_at, i.ended_at from wf.apv_instance i left join wf.apv_flow_version v on v.id = i.flow_version_id where i.id = ?",
                                (rs, rowNum) ->
                                        new InstanceRow(
                                                rs.getObject("id", UUID.class),
                                                rs.getString("doc_type"),
                                                rs.getObject("doc_id", UUID.class),
                                                rs.getString("doc_no"),
                                                rs.getString("doc_title"),
                                                rs.getString("gate_code"),
                                                rs.getString("flow_code"),
                                                (Integer) rs.getObject("version_no"),
                                                rs.getString("status"),
                                                rs.getObject("applicant_user_id", UUID.class),
                                                rs.getObject("started_at", OffsetDateTime.class),
                                                rs.getObject("ended_at", OffsetDateTime.class)),
                                instanceId)
                        .stream()
                        .findFirst()
                        .orElseThrow(ApprovalServiceImpl::notFound);
        List<ApprovalTaskView> tasks =
                jdbcTemplate.query(
                        "select t.id, t.instance_id, i.doc_type, i.doc_id, i.doc_title, t.node_code, t.node_name, t.created_at, t.version, t.status, t.due_at, t.done_at, t.delegated_from_user_id, i.applicant_user_id, t.assignee_user_id, v.definition::text as flow_definition from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id left join wf.apv_flow_version v on v.id = i.flow_version_id where t.instance_id = ? order by t.created_at, t.id",
                        this::taskView,
                        instanceId);
        List<com.plant.eam.approval.api.ApprovalHistoryItem> history =
                historyForInstance(instanceId);
        return new com.plant.eam.approval.api.ApprovalInstanceView(
                instance.id(),
                instance.docType(),
                instance.docId(),
                instance.docNo(),
                instance.docTitle(),
                instance.gateCode(),
                instance.flowCode(),
                instance.flowVersionNo(),
                instance.status(),
                instance.applicantUserId(),
                instance.startedAt(),
                instance.endedAt(),
                tasks,
                history);
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.plant.eam.approval.api.ApprovalHistoryItem> history(
            String docType, UUID docId) {
        CurrentUser current = currentUserApi.current();
        var instances =
                jdbcTemplate.query(
                        "select id from wf.apv_instance i where i.doc_type=? and i.doc_id=? and (? or i.applicant_user_id=? or exists (select 1 from wf.apv_task t where t.instance_id=i.id and t.assignee_user_id=?)) order by started_at,id",
                        (rs, n) -> rs.getObject(1, UUID.class),
                        docType,
                        docId,
                        participantApi.isParticipant(docType, docId, current.id()),
                        current.id(),
                        current.id());
        if (instances.isEmpty()) throw notFound();
        return instances.stream().flatMap(id -> historyForInstance(id).stream()).toList();
    }

    private boolean canReadInstance(UUID instanceId, UUID userId) {
        return jdbcTemplate
                .query(
                        "select doc_type,doc_id,(i.applicant_user_id=? or exists (select 1 from wf.apv_task t where t.instance_id=i.id and t.assignee_user_id=?)) as assigned from wf.apv_instance i where i.id=?",
                        (rs, n) ->
                                rs.getBoolean("assigned")
                                        || participantApi.isParticipant(
                                                rs.getString("doc_type"),
                                                rs.getObject("doc_id", UUID.class),
                                                userId),
                        userId,
                        userId,
                        instanceId)
                .stream()
                .anyMatch(Boolean.TRUE::equals);
    }

    private List<com.plant.eam.approval.api.ApprovalHistoryItem> historyForInstance(
            UUID instanceId) {
        return jdbcTemplate.query(
                "select id, instance_id, task_id, node_code, action, operator_id, operator_name, target_user_ids, target_node_code, opinion, occurred_at from wf.apv_action_log where instance_id = ? order by occurred_at, id",
                (rs, rowNum) -> {
                    java.sql.Array sqlArray = rs.getArray("target_user_ids");
                    List<UUID> targetUserIds =
                            sqlArray == null
                                    ? List.of()
                                    : java.util.Arrays.asList((UUID[]) sqlArray.getArray());
                    return new com.plant.eam.approval.api.ApprovalHistoryItem(
                            rs.getObject("id", UUID.class),
                            rs.getObject("instance_id", UUID.class),
                            rs.getObject("task_id", UUID.class),
                            rs.getString("node_code"),
                            rs.getString("action"),
                            rs.getObject("operator_id", UUID.class),
                            rs.getString("operator_name"),
                            targetUserIds,
                            rs.getString("target_node_code"),
                            rs.getString("opinion"),
                            rs.getObject("occurred_at", OffsetDateTime.class));
                },
                instanceId);
    }

    private ApprovalTaskView taskView(java.sql.ResultSet rs, int rowNum)
            throws java.sql.SQLException {
        UUID delegatedFromUserId = rs.getObject("delegated_from_user_id", UUID.class);
        String status = rs.getString("status");
        String delegatedFromUserName =
                delegatedFromUserId == null
                        ? null
                        : userQueryApi
                                .user(delegatedFromUserId)
                                .map(UserRef::personId)
                                .filter(java.util.Objects::nonNull)
                                .map(orgQueryApi::person)
                                .map(PersonRef::name)
                                .orElse(delegatedFromUserId.toString());
        List<String> availableActions = List.of();
        String definitionJson = rs.getString("flow_definition");
        if ("PENDING".equals(status) && definitionJson != null) {
            ApprovalFlowNodeDefinition taskNode =
                    node(readDefinition(definitionJson), rs.getString("node_code"));
            List<String> actions = new ArrayList<>(List.of("APPROVE", "REJECT", "RETURN"));
            if (Boolean.TRUE.equals(taskNode.allowTransfer())) actions.add("TRANSFER");
            if (Boolean.TRUE.equals(taskNode.allowAddSign())) actions.add("ADD_SIGN");
            if (!(Boolean.TRUE.equals(taskNode.excludeApplicant())
                    && rs.getObject("applicant_user_id", UUID.class)
                            .equals(rs.getObject("assignee_user_id", UUID.class)))) {
                availableActions = List.copyOf(actions);
            }
        }
        return new ApprovalTaskView(
                rs.getObject("id", UUID.class),
                rs.getObject("instance_id", UUID.class),
                rs.getString("doc_type"),
                rs.getObject("doc_id", UUID.class),
                rs.getString("doc_title"),
                rs.getString("node_name"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getLong("version"),
                status,
                rs.getObject("due_at", OffsetDateTime.class),
                rs.getObject("done_at", OffsetDateTime.class),
                delegatedFromUserId,
                delegatedFromUserName,
                availableActions);
    }

    private TaskRow pendingTask(UUID taskId, long expectedVersion, UUID operatorId) {
        TaskRow task =
                jdbcTemplate
                        .query(
                                "select t.id, t.instance_id, t.engine_task_id, t.node_code, t.assignee_user_id, t.version, i.doc_type, i.doc_id, i.doc_title, i.gate_code, i.flow_code, i.flow_version_id, i.facts::text, i.applicant_user_id, i.engine_instance_id from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id where t.id = ? and t.status = 'PENDING'",
                                (rs, rowNum) ->
                                        new TaskRow(
                                                rs.getObject("id", UUID.class),
                                                rs.getObject("instance_id", UUID.class),
                                                rs.getString("engine_task_id"),
                                                rs.getString("node_code"),
                                                rs.getObject("assignee_user_id", UUID.class),
                                                rs.getLong("version"),
                                                rs.getString("doc_type"),
                                                rs.getObject("doc_id", UUID.class),
                                                rs.getString("doc_title"),
                                                rs.getString("gate_code"),
                                                rs.getString("flow_code"),
                                                rs.getObject("flow_version_id", UUID.class),
                                                rs.getString("facts"),
                                                rs.getObject("applicant_user_id", UUID.class),
                                                rs.getString("engine_instance_id")),
                                taskId)
                        .stream()
                        .findFirst()
                        .orElseThrow(ApprovalServiceImpl::notFound);
        if (!task.assigneeUserId().equals(operatorId)) throw notFound();
        if (task.version() != expectedVersion)
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        requireEligibleActor(
                task, node(flowDefinition(task.flowVersionId()), task.nodeCode()), operatorId);
        return task;
    }

    private static boolean excluded(TaskRow task, ApprovalFlowNodeDefinition node, UUID actor) {
        return Boolean.TRUE.equals(node.excludeApplicant()) && task.applicantUserId().equals(actor);
    }

    private void requireEligibleActor(TaskRow task, ApprovalFlowNodeDefinition node, UUID actor) {
        if (excluded(task, node, actor)
                || userQueryApi.user(actor).filter(UserRef::active).isEmpty()) throw notFound();
    }

    private TaskRow pendingTaskForAdmin(UUID taskId, long expectedVersion) {
        TaskRow task =
                jdbcTemplate
                        .query(
                                "select t.id, t.instance_id, t.engine_task_id, t.node_code, t.assignee_user_id, t.version, i.doc_type, i.doc_id, i.doc_title, i.gate_code, i.flow_code, i.flow_version_id, i.facts::text, i.applicant_user_id, i.engine_instance_id from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id where t.id = ? and t.status = 'PENDING' for update of t, i",
                                (rs, rowNum) ->
                                        new TaskRow(
                                                rs.getObject("id", UUID.class),
                                                rs.getObject("instance_id", UUID.class),
                                                rs.getString("engine_task_id"),
                                                rs.getString("node_code"),
                                                rs.getObject("assignee_user_id", UUID.class),
                                                rs.getLong("version"),
                                                rs.getString("doc_type"),
                                                rs.getObject("doc_id", UUID.class),
                                                rs.getString("doc_title"),
                                                rs.getString("gate_code"),
                                                rs.getString("flow_code"),
                                                rs.getObject("flow_version_id", UUID.class),
                                                rs.getString("facts"),
                                                rs.getObject("applicant_user_id", UUID.class),
                                                rs.getString("engine_instance_id")),
                                taskId)
                        .stream()
                        .findFirst()
                        .orElseThrow(ApprovalServiceImpl::notFound);
        if (task.version() != expectedVersion)
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        return task;
    }

    private void markTaskDone(
            TaskRow task,
            long expectedVersion,
            String action,
            String opinion,
            CurrentUser operator,
            OffsetDateTime now) {
        int changed =
                jdbcTemplate.update(
                        "update wf.apv_task set status = 'DONE', action = ?, opinion = ?, done_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status = 'PENDING' and assignee_user_id = ?",
                        action,
                        opinion,
                        now,
                        now,
                        operator.id(),
                        task.id(),
                        expectedVersion,
                        operator.id());
        if (changed != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private void cancelPendingTasks(UUID instanceId, UUID operatorId, OffsetDateTime now) {
        jdbcTemplate.update(
                "update wf.apv_task set status = 'CANCELLED', updated_at = ?, updated_by = ?, version = version + 1 where instance_id = ? and status = 'PENDING'",
                now,
                operatorId,
                instanceId);
    }

    private void closeInstance(
            TaskRow task,
            String status,
            ApprovalResult result,
            String opinion,
            CurrentUser operator,
            OffsetDateTime now) {
        int changed =
                jdbcTemplate.update(
                        "update wf.apv_instance set status = ?, ended_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'RUNNING'",
                        status,
                        now,
                        now,
                        operator.id(),
                        task.instanceId());
        if (changed != 1) throw new BizException(ApprovalErrors.TASK_ACTION_INVALID);
        completions.publish(
                new ApprovalCompleted(
                        task.instanceId(),
                        task.docType(),
                        task.docId(),
                        task.gateCode(),
                        result,
                        opinion));
        notifyApplicant(task.applicantUserId(), result);
    }

    private void publishCompletion(
            InstanceActionRow instance, ApprovalResult result, String opinion) {
        completions.publish(
                new ApprovalCompleted(
                        instance.id(),
                        instance.docType(),
                        instance.docId(),
                        instance.gateCode(),
                        result,
                        opinion));
        notifyApplicant(instance.applicantUserId(), result);
    }

    private void notifyApplicant(UUID applicantUserId, ApprovalResult result) {
        String title =
                switch (result) {
                    case APPROVED -> "审批已通过";
                    case REJECTED -> "审批已驳回";
                    case RETURNED -> "审批已退回";
                    case WITHDRAWN -> "审批已撤回";
                };
        notifyApi.publish(
                new NotifyCommand(
                        applicantUserId,
                        ApprovalCompleted.TYPE,
                        "RESULT",
                        title,
                        "请登录系统查看单据状态。",
                        null,
                        null));
    }

    private InstanceActionRow activeInstance(UUID instanceId) {
        return jdbcTemplate
                .query(
                        "select id, doc_type, doc_id, doc_title, gate_code, flow_code, engine_instance_id, applicant_user_id from wf.apv_instance where id = ? and status = 'RUNNING'",
                        (rs, rowNum) ->
                                new InstanceActionRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class),
                                        rs.getString("doc_title"),
                                        rs.getString("gate_code"),
                                        rs.getString("flow_code"),
                                        rs.getString("engine_instance_id"),
                                        rs.getObject("applicant_user_id", UUID.class)),
                        instanceId)
                .stream()
                .findFirst()
                .orElseThrow(ApprovalServiceImpl::notFound);
    }

    private void auditAction(
            TaskRow task, UUID taskId, CurrentUser operator, String action, String summary) {
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        action,
                        "approval",
                        task.docType(),
                        task.docId(),
                        operator.id(),
                        operator.username(),
                        summary,
                        Map.of("taskId", taskId)));
    }

    private void audit(
            InstanceActionRow instance, CurrentUser operator, String action, String summary) {
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        action,
                        "approval",
                        instance.docType(),
                        instance.docId(),
                        operator.id(),
                        operator.username(),
                        summary,
                        Map.of("instanceId", instance.id(), "flowCode", instance.flowCode())));
    }

    private ApproverResolution resolve(
            String docType,
            ApprovalFlowNodeDefinition node,
            Map<String, Object> facts,
            UUID applicantUserId) {
        return approverResolver.resolve(
                docType,
                objectMapper.valueToTree(node.approvers()),
                objectMapper.valueToTree(node.fallback()),
                node.excludeApplicant(),
                facts,
                applicantUserId);
    }

    private ApprovalFlowDefinition flowDefinition(UUID versionId) {
        if (versionId == null) throw new BizException(ApprovalErrors.FLOW_VERSION_NOT_FOUND);
        String json =
                jdbcTemplate
                        .query(
                                "select definition::text from wf.apv_flow_version where id = ? and status in ('PUBLISHED', 'RETIRED')",
                                (rs, rowNum) -> rs.getString(1),
                                versionId)
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(ApprovalErrors.FLOW_VERSION_NOT_FOUND));
        ApprovalFlowDefinition definition = readDefinition(json);
        flowValidator.validate(definition);
        return definition;
    }

    private ApprovalFlowDefinition readDefinition(String json) {
        try {
            return objectMapper.readValue(json, ApprovalFlowDefinition.class);
        } catch (JacksonException exception) {
            throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
        }
    }

    private Map<String, Object> readFacts(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (JacksonException exception) {
            throw new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID);
        }
    }

    private ApprovalFlowNodeDefinition node(ApprovalFlowDefinition definition, String nodeCode) {
        return definition.nodes().stream()
                .filter(candidate -> candidate.nodeCode().equals(nodeCode))
                .findFirst()
                .orElseThrow(() -> new BizException(ApprovalErrors.FLOW_DEFINITION_INVALID));
    }

    private void synchronizeTasks(
            UUID instanceId,
            String docType,
            UUID docId,
            ApprovalFlowDefinition definition,
            List<EngineTaskRef> engineTasks,
            Map<UUID, UUID> delegatedFromUserIds,
            Map<String, Object> facts,
            CurrentUser operator,
            OffsetDateTime now) {
        Set<String> activeKeys = new LinkedHashSet<>();
        Set<String> processedCcNodes = new LinkedHashSet<>();
        for (EngineTaskRef engineTask : engineTasks) {
            activeKeys.add(taskKey(engineTask.id(), engineTask.assigneeUserId()));
        }
        List<PendingTask> pending =
                jdbcTemplate.query(
                        "select id, engine_task_id, assignee_user_id from wf.apv_task where instance_id = ? and status = 'PENDING'",
                        (rs, rowNum) ->
                                new PendingTask(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("engine_task_id"),
                                        rs.getObject("assignee_user_id", UUID.class)),
                        instanceId);
        for (PendingTask pendingTask : pending) {
            if (!activeKeys.contains(
                    taskKey(pendingTask.engineTaskId(), pendingTask.assigneeUserId()))) {
                jdbcTemplate.update(
                        "update wf.apv_task set status = 'CANCELLED', updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'PENDING'",
                        now,
                        operator.id(),
                        pendingTask.id());
            }
        }
        for (EngineTaskRef engineTask : engineTasks) {
            boolean exists =
                    jdbcTemplate.queryForObject(
                                    "select count(*) from wf.apv_task where instance_id = ? and engine_task_id = ? and assignee_user_id = ? and status = 'PENDING'",
                                    Integer.class,
                                    instanceId,
                                    engineTask.id(),
                                    engineTask.assigneeUserId())
                            > 0;
            if (exists) continue;
            ApprovalFlowNodeDefinition node = node(definition, engineTask.nodeCode());
            if (processedCcNodes.add(node.nodeCode())) {
                createCcRows(instanceId, docType, docId, node, facts, now);
            }
            OffsetDateTime dueAt =
                    node.timeoutMinutes() == null ? null : now.plusMinutes(node.timeoutMinutes());
            UUID taskId = ids.newId();
            jdbcTemplate.update(
                    "insert into wf.apv_task (id, created_at, created_by, updated_at, updated_by, version, instance_id, engine_task_id, node_code, node_name, assignee_user_id, delegated_from_user_id, due_at, status) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, 'PENDING')",
                    taskId,
                    now,
                    operator.id(),
                    now,
                    operator.id(),
                    instanceId,
                    engineTask.id(),
                    engineTask.nodeCode(),
                    engineTask.nodeName(),
                    engineTask.assigneeUserId(),
                    delegatedFromUserIds.get(engineTask.assigneeUserId()),
                    dueAt);
            participantApi.add(docType, docId, engineTask.assigneeUserId(), "APPROVER");
            eventPublisher.publishEvent(
                    new ApprovalTaskCreated(
                            taskId,
                            instanceId,
                            docType,
                            docId,
                            engineTask.assigneeUserId(),
                            dueAt));
            notifyApi.publish(
                    new NotifyCommand(
                            engineTask.assigneeUserId(),
                            ApprovalTaskCreated.TYPE,
                            "TODO",
                            "有新的审批待办",
                            "请登录系统查看并处理。",
                            null,
                            null));
        }
    }

    private void createCcRows(
            UUID instanceId,
            String docType,
            UUID docId,
            ApprovalFlowNodeDefinition node,
            Map<String, Object> facts,
            OffsetDateTime now) {
        if (node.cc().isEmpty()) return;
        List<UserRef> recipients =
                approverResolver.resolveRecipients(objectMapper.valueToTree(node.cc()), facts);
        for (UserRef recipient : recipients) {
            int inserted =
                    jdbcTemplate.update(
                            "insert into wf.apv_cc (id, instance_id, user_id, created_at) select ?, ?, ?, ? where not exists (select 1 from wf.apv_cc where instance_id = ? and user_id = ?)",
                            ids.newId(),
                            instanceId,
                            recipient.id(),
                            now,
                            instanceId,
                            recipient.id());
            if (inserted != 1) continue;
            participantApi.add(docType, docId, recipient.id(), "CC");
            notifyApi.publish(
                    new NotifyCommand(
                            recipient.id(),
                            "approval.cc.created",
                            "TODO",
                            "有新的审批抄送",
                            "请登录系统查看抄送单据。",
                            null,
                            null));
        }
    }

    private String taskKey(String engineTaskId, UUID assigneeUserId) {
        return engineTaskId + ":" + assigneeUserId;
    }

    private void writeAction(
            UUID instanceId,
            UUID taskId,
            String nodeCode,
            String action,
            CurrentUser operator,
            List<UUID> targetUserIds,
            String targetNodeCode,
            String opinion,
            OffsetDateTime occurredAt) {
        jdbcTemplate.update(
                connection -> {
                    var statement =
                            connection.prepareStatement(
                                    "insert into wf.apv_action_log (instance_id, task_id, node_code, action, operator_id, operator_name, target_user_ids, target_node_code, opinion, occurred_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
                    statement.setObject(1, instanceId);
                    statement.setObject(2, taskId);
                    statement.setString(3, nodeCode);
                    statement.setString(4, action);
                    statement.setObject(5, operator.id());
                    statement.setString(6, operator.username());
                    if (targetUserIds == null || targetUserIds.isEmpty()) {
                        statement.setNull(7, Types.ARRAY);
                    } else {
                        statement.setArray(
                                7, connection.createArrayOf("uuid", targetUserIds.toArray()));
                    }
                    statement.setString(8, targetNodeCode);
                    statement.setString(9, opinion);
                    statement.setObject(10, occurredAt);
                    return statement;
                });
    }

    private void auditFallback(
            CurrentUser operator,
            String docType,
            UUID docId,
            String flowCode,
            ApprovalFlowNodeDefinition node,
            List<UUID> targetUserIds) {
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        "approval.approver.fallback",
                        "approval",
                        docType,
                        docId,
                        operator.id(),
                        operator.username(),
                        "审批人解析使用了后备策略",
                        Map.of(
                                "flowCode", flowCode,
                                "nodeCode", node.nodeCode(),
                                "targetUserIds", targetUserIds)));
    }

    private void notifyAdministratorFallback(
            List<UUID> recipientIds, String docType, UUID docId, String nodeCode) {
        for (UUID recipientId : recipientIds) {
            notifyApi.publish(
                    new NotifyCommand(
                            recipientId,
                            "approval.approver.fallback",
                            "ALERT",
                            "审批任务已由管理员接管",
                            "审批节点未解析到可用审批人，请检查流程配置和组织任职。",
                            docType,
                            docId));
        }
    }

    private static BizException notFound() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private record Flow(UUID versionId, int versionNo, String definition) {}

    private record PendingTask(UUID id, String engineTaskId, UUID assigneeUserId) {}

    private record InstanceRow(
            UUID id,
            String docType,
            UUID docId,
            String docNo,
            String docTitle,
            String gateCode,
            String flowCode,
            Integer flowVersionNo,
            String status,
            UUID applicantUserId,
            OffsetDateTime startedAt,
            OffsetDateTime endedAt) {}

    private record InstanceActionRow(
            UUID id,
            String docType,
            UUID docId,
            String docTitle,
            String gateCode,
            String flowCode,
            String engineInstanceId,
            UUID applicantUserId) {}

    private record TaskRow(
            UUID id,
            UUID instanceId,
            String engineTaskId,
            String nodeCode,
            UUID assigneeUserId,
            long version,
            String docType,
            UUID docId,
            String docTitle,
            String gateCode,
            String flowCode,
            UUID flowVersionId,
            String facts,
            UUID applicantUserId,
            String engineInstanceId) {}
}

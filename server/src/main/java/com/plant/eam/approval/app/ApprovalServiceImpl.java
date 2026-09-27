package com.plant.eam.approval.app;

import com.plant.eam.approval.api.ApprovalCompleted;
import com.plant.eam.approval.api.ApprovalQueryApi;
import com.plant.eam.approval.api.ApprovalResult;
import com.plant.eam.approval.api.ApprovalService;
import com.plant.eam.approval.api.ApprovalTaskCreated;
import com.plant.eam.approval.api.ApprovalTaskView;
import com.plant.eam.approval.api.StartApproval;
import com.plant.eam.approval.domain.ApprovalErrors;
import com.plant.eam.approval.infra.engine.ApprovalEnginePort;
import com.plant.eam.approval.infra.engine.EngineInstanceRef;
import com.plant.eam.approval.infra.engine.EngineTaskRef;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.ParticipantApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.web.BizException;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyCommand;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class ApprovalServiceImpl implements ApprovalService, ApprovalQueryApi {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final ApprovalEnginePort enginePort;
    private final ParticipantApi participantApi;
    private final CurrentUserApi currentUserApi;
    private final NotifyApi notifyApi;
    private final AuditApi auditApi;
    private final ApplicationEventPublisher eventPublisher;
    private final Ids ids;
    private final Clock clock;

    public ApprovalServiceImpl(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            ApprovalEnginePort enginePort,
            ParticipantApi participantApi,
            CurrentUserApi currentUserApi,
            NotifyApi notifyApi,
            AuditApi auditApi,
            ApplicationEventPublisher eventPublisher,
            Ids ids,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.enginePort = enginePort;
        this.participantApi = participantApi;
        this.currentUserApi = currentUserApi;
        this.notifyApi = notifyApi;
        this.auditApi = auditApi;
        this.eventPublisher = eventPublisher;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public UUID start(StartApproval command) {
        CurrentUser operator = currentUserApi.current();
        Flow flow =
                jdbcTemplate
                        .query(
                                "select engine_def_id, engine_def_version from wf.apv_flow where flow_code = ? and doc_type = ? and gate_code = ? and enabled = true",
                                (rs, rowNum) ->
                                        new Flow(
                                                rs.getString("engine_def_id"),
                                                rs.getInt("engine_def_version")),
                                command.flowCode(),
                                command.docType(),
                                command.gateCode())
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(ApprovalErrors.FLOW_UNAVAILABLE));
        OffsetDateTime now = OffsetDateTime.now(clock);
        EngineInstanceRef engineInstance =
                enginePort.start(
                        command.flowCode(),
                        command.docId(),
                        command.approverUserId(),
                        command.facts());
        List<EngineTaskRef> engineTasks = enginePort.tasks(engineInstance.id());
        if (engineTasks.isEmpty()) {
            throw new BizException(ApprovalErrors.TASK_NOT_CREATED);
        }
        UUID instanceId = ids.newId();
        jdbcTemplate.update(
                "insert into wf.apv_instance (id, created_at, created_by, updated_at, updated_by, version, doc_type, doc_id, doc_no, doc_title, gate_code, flow_code, engine_instance_id, engine_def_version, status, applicant_user_id, facts, started_at) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, 'RUNNING', ?, ?::jsonb, ?)",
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
                flow.version(),
                command.applicantUserId(),
                objectMapper.writeValueAsString(command.facts()),
                now);
        for (EngineTaskRef engineTask : engineTasks) {
            UUID taskId = ids.newId();
            jdbcTemplate.update(
                    "insert into wf.apv_task (id, created_at, created_by, updated_at, updated_by, version, instance_id, engine_task_id, node_code, node_name, assignee_user_id, status) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, 'PENDING')",
                    taskId,
                    now,
                    operator.id(),
                    now,
                    operator.id(),
                    instanceId,
                    engineTask.id(),
                    engineTask.nodeCode(),
                    engineTask.nodeName(),
                    command.approverUserId());
            participantApi.add(
                    command.docType(), command.docId(), command.approverUserId(), "APPROVER");
            eventPublisher.publishEvent(
                    new ApprovalTaskCreated(
                            taskId,
                            instanceId,
                            command.docType(),
                            command.docId(),
                            command.approverUserId(),
                            null));
            notifyApi.publish(
                    new NotifyCommand(
                            command.approverUserId(),
                            ApprovalTaskCreated.TYPE,
                            "TODO",
                            "有新的审批待办",
                            command.title(),
                            command.docType(),
                            command.docId()));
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
        CurrentUser operator = currentUserApi.current();
        List<TaskRow> rows =
                jdbcTemplate.query(
                        "select t.id, t.instance_id, t.engine_task_id, t.assignee_user_id, t.version, i.doc_type, i.doc_id, i.doc_title, i.gate_code, i.applicant_user_id, i.engine_instance_id from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id where t.id = ? and t.status = 'PENDING'",
                        (rs, rowNum) ->
                                new TaskRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("instance_id", UUID.class),
                                        rs.getString("engine_task_id"),
                                        rs.getObject("assignee_user_id", UUID.class),
                                        rs.getLong("version"),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class),
                                        rs.getString("doc_title"),
                                        rs.getString("gate_code"),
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
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbcTemplate.update(
                        "update wf.apv_task set status = 'DONE', action = 'APPROVE', opinion = ?, done_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status = 'PENDING'",
                        opinion,
                        now,
                        now,
                        operator.id(),
                        taskId,
                        expectedVersion);
        if (updated != 1) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        EngineInstanceRef engineInstance =
                enginePort.approve(task.engineTaskId(), operator.id(), opinion);
        List<EngineTaskRef> pendingTasks = enginePort.tasks(task.engineInstanceId());
        if (pendingTasks.isEmpty()) {
            jdbcTemplate.update(
                    "update wf.apv_instance set status = 'APPROVED', ended_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'RUNNING'",
                    now,
                    now,
                    operator.id(),
                    task.instanceId());
            eventPublisher.publishEvent(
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
                            task.docTitle(),
                            task.docType(),
                            task.docId()));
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
    @Transactional(readOnly = true)
    public List<ApprovalTaskView> todo(UUID userId) {
        CurrentUser current = currentUserApi.current();
        if (!current.id().equals(userId)) {
            throw notFound();
        }
        return jdbcTemplate.query(
                "select t.id, t.instance_id, i.doc_type, i.doc_id, i.doc_title, t.node_name, t.created_at, t.version from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id where t.assignee_user_id = ? and t.status = 'PENDING' order by t.created_at desc",
                (rs, rowNum) ->
                        new ApprovalTaskView(
                                rs.getObject("id", UUID.class),
                                rs.getObject("instance_id", UUID.class),
                                rs.getString("doc_type"),
                                rs.getObject("doc_id", UUID.class),
                                rs.getString("doc_title"),
                                rs.getString("node_name"),
                                rs.getObject("created_at", OffsetDateTime.class),
                                rs.getLong("version")),
                userId);
    }

    private static BizException notFound() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private record Flow(String engineDefinitionId, int version) {}

    private record TaskRow(
            UUID id,
            UUID instanceId,
            String engineTaskId,
            UUID assigneeUserId,
            long version,
            String docType,
            UUID docId,
            String docTitle,
            String gateCode,
            UUID applicantUserId,
            String engineInstanceId) {}
}

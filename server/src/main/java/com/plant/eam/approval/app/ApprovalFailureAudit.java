package com.plant.eam.approval.app;

import com.plant.eam.approval.api.StartApproval;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.iam.api.CurrentUser;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Persists fail-closed approval audit records even when the initiating transaction rolls back. */
@Service
public class ApprovalFailureAudit {

    private final AuditApi auditApi;

    public ApprovalFailureAudit(AuditApi auditApi) {
        this.auditApi = auditApi;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void noApprover(CurrentUser actor, StartApproval command, String nodeCode) {
        noApprover(
                actor,
                command.docType(),
                command.docId(),
                command.flowCode(),
                command.gateCode(),
                nodeCode);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void noApprover(
            CurrentUser actor,
            String docType,
            UUID docId,
            String flowCode,
            String gateCode,
            String nodeCode) {
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        "approval.instance.start.failed",
                        "approval",
                        docType,
                        docId,
                        actor.id(),
                        actor.username(),
                        "审批启动失败：未解析到可办理人员",
                        Map.of(
                                "flowCode", flowCode,
                                "gateCode", gateCode,
                                "nodeCode", nodeCode)));
    }
}

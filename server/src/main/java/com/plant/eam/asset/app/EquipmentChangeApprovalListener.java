package com.plant.eam.asset.app;

import com.plant.eam.approval.api.ApprovalCompleted;
import com.plant.eam.approval.api.ApprovalResult;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.lifecycle.api.StateLogApi;
import com.plant.eam.lifecycle.api.StateLogEntry;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/** 规格：B01第4节，设备变动申请审批通过/驳回/退回申请人。 */
@Component
public class EquipmentChangeApprovalListener {

    private static final String DOC_TYPE = "EQUIP_CHANGE";

    private final JdbcTemplate jdbc;
    private final StateLogApi stateLogApi;
    private final AuditApi auditApi;
    private final Clock clock;

    public EquipmentChangeApprovalListener(
            JdbcTemplate jdbc, StateLogApi stateLogApi, AuditApi auditApi, Clock clock) {
        this.jdbc = jdbc;
        this.stateLogApi = stateLogApi;
        this.auditApi = auditApi;
        this.clock = clock;
    }

    @ApplicationModuleListener
    public void onApprovalCompleted(ApprovalCompleted event) {
        if (!DOC_TYPE.equals(event.docType())) {
            return;
        }
        String target = targetState(event.result());
        if (target == null) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        int updated =
                jdbc.update(
                        "update asset.equipment_change set status=?,updated_at=?,version=version+1 where id=? and status='PENDING_APPROVAL'",
                        target,
                        now,
                        event.docId());
        if (updated == 0) {
            return;
        }
        stateLogApi.append(
                new StateLogEntry(
                        DOC_TYPE,
                        event.docId(),
                        "PENDING_APPROVAL",
                        target,
                        event.result().name(),
                        false,
                        true,
                        event.lastOpinion(),
                        null,
                        null,
                        null,
                        now));
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        "asset.change.approval-completed",
                        "asset",
                        DOC_TYPE,
                        event.docId(),
                        null,
                        null,
                        "设备变动申请审批结束",
                        Map.of("result", event.result().name())));
    }

    private static String targetState(ApprovalResult result) {
        return switch (result) {
            case APPROVED -> "APPROVED";
            case REJECTED -> "REJECTED";
            case RETURNED -> "DRAFT";
            case WITHDRAWN -> null;
        };
    }
}

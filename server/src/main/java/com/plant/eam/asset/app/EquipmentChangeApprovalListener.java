package com.plant.eam.asset.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.lifecycle.api.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** B01第4节/Q-583：仅当前提交绑定且经拥有方证明的真实审批结果可推进申请。 */
@Component
@NoDataScope(reason = "Q-583可信完成及当前绑定；Q-585报废恢复另核真实后台身份、独立执行实例及当前申请/设备WRITE")
public class EquipmentChangeApprovalListener {
    private static final String DOC_TYPE = "EQUIP_CHANGE", GATE = "APPROVAL";
    private final EquipmentScrapLifecycle scraps;
    private final JdbcTemplate jdbc;
    private final StateLogApi stateLogApi;
    private final AuditApi auditApi;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final ApprovalCompletionProofApi proofs;

    public EquipmentChangeApprovalListener(
            EquipmentScrapLifecycle scraps,
            JdbcTemplate jdbc,
            StateLogApi stateLogApi,
            AuditApi auditApi,
            Clock clock,
            ObjectMapper mapper,
            ApprovalCompletionProofApi proofs) {
        this.scraps = scraps;
        this.jdbc = jdbc;
        this.stateLogApi = stateLogApi;
        this.auditApi = auditApi;
        this.clock = clock;
        this.mapper = mapper;
        this.proofs = proofs;
    }

    @ApplicationModuleListener(
            condition =
                    ApprovalDelivery.REPLAY_OR
                            + "#p0.docType() == 'EQUIP_CHANGE' and #p0.gateCode() == 'APPROVAL'")
    public void onApprovalCompleted(ApprovalCompleted event) {
        if (event == null
                || !DOC_TYPE.equals(event.docType())
                || !GATE.equals(event.gateCode())
                || event.docId() == null
                || event.instanceId() == null
                || event.result() == null) return;
        String target = targetState(event.result());
        var applications =
                rows(
                        "select to_jsonb(c) from asset.equipment_change c where id=? for update",
                        event.docId());
        if (applications.size() != 1
                || !"PENDING_APPROVAL".equals(applications.getFirst().path("status").asText()))
            return;
        boolean scrap = "SCRAP".equals(applications.getFirst().path("change_type").asText());
        // Q-635 仅撤回未执行的当前申请，审批模块核验申请人，以下仍核对绑定和完成事实。
        if (!scrap
                && event.result() == ApprovalResult.WITHDRAWN
                && applications.getFirst().hasNonNull("executed_at")) return;
        int version = applications.getFirst().path("version").asInt();
        var bindings = bindings(event.docId());
        var matches =
                bindings.stream()
                        .filter(
                                b ->
                                        b.path("source_version").asInt() == version - 1
                                                && event.instanceId()
                                                        .toString()
                                                        .equals(b.path("instance_id").asText())
                                                && GATE.equals(b.path("gate_code").asText()))
                        .toList();
        if (matches.size() != 1) return;
        var proof = proofs.prove(event);
        if (proof.isEmpty()) return;
        proof.get().verify();
        EquipmentScrapLifecycle.Recovery recovery = null;
        if (scrap && event.result() != ApprovalResult.APPROVED)
            recovery =
                    scraps.restore(
                            applications.getFirst(), target, proof.get(), event.instanceId());
        UUID actualActor = recovery == null ? null : recovery.actorId();
        String actualName = recovery == null ? null : recovery.operatorName();
        OffsetDateTime now = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        int updated =
                jdbc.update(
                        """
                update asset.equipment_change set status=?,updated_at=?,updated_by=coalesce(?,updated_by),version=version+1
                where id=? and status='PENDING_APPROVAL' and version=?
                """,
                        target,
                        now,
                        actualActor,
                        event.docId(),
                        version);
        if (updated != 1) throw conflict();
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
                        actualActor,
                        actualName,
                        null,
                        now));
        var frozen =
                rows("select to_jsonb(c) from asset.equipment_change c where id=?", event.docId());
        Runnable verify =
                () -> {
                    proof.get().verify();
                    if (!frozen.equals(
                                    rows(
                                            "select to_jsonb(c) from asset.equipment_change c where id=?",
                                            event.docId()))
                            || !bindings.equals(bindings(event.docId()))) throw conflict();
                };
        verify.run();
        if (auditApi.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.change.approval-completed",
                                "asset",
                                DOC_TYPE,
                                event.docId(),
                                actualActor,
                                actualName,
                                "设备变动申请审批结束",
                                Map.of(
                                        "result",
                                        event.result().name(),
                                        "instanceId",
                                        event.instanceId(),
                                        "completionId",
                                        proof.get().completionId())))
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
    }

    private List<JsonNode> bindings(UUID id) {
        return rows(
                """
                select to_jsonb(b) from asset.equipment_change_approval b where change_id=? order by source_version
                """,
                id);
    }

    private List<JsonNode> rows(String sql, UUID id) {
        // sql-ok: Q-583仅本类固定SQL，申请编号绑定，无外部片段。
        return jdbc.query(sql, (rs, n) -> mapper.readTree(rs.getString(1)), id);
    }

    private BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private static String targetState(ApprovalResult result) {
        return switch (result) {
            case APPROVED -> "APPROVED";
            case REJECTED -> "REJECTED";
            case RETURNED, WITHDRAWN -> "DRAFT";
        };
    }
}

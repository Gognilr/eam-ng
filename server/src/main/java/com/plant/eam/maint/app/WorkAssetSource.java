package com.plant.eam.maint.app;

import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.maint.spi.WorkEvidence;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Q-546 资产写入只消费同一操作人真实业务动作的原件，核对实物、依据、动作种类与完整内容。 */
@Component
class WorkAssetSource implements EquipmentBusinessSourceProvider {
    private final JdbcTemplate db;
    private final DataScopeChecker scope;
    private final PermissionApi permissions;
    private final List<WorkEvidence> evidence;
    private final ObjectMapper json;

    WorkAssetSource(
            JdbcTemplate db,
            DataScopeChecker scope,
            PermissionApi permissions,
            List<WorkEvidence> evidence,
            ObjectMapper json) {
        this.db = db;
        this.scope = scope;
        this.permissions = permissions;
        this.evidence = List.copyOf(evidence);
        this.json = json;
    }

    public String docType() {
        return "WO";
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<OutsideRepair> repairs;

    public Authorization verify(Request request) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null && "WO".equals(request.docType()))
            return repairs.getObject().verify(request);
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal u)
                || !docType().equals(request.docType())
                || evidence.size() != 1) throw WorkOrderService.denied();
        scope.requireWrite("WO", request.docId());
        if (request.kind() == WriteKind.EVENT
                && request.payload() != null
                && "PART_REPLACE".equals(request.payload().path("eventType").asText())) {
            if (!permissions.has(u.userId(), "maint:wo:execute")
                    || !permissions.has(u.userId(), "maint:wo:view"))
                throw WorkOrderService.denied();
            var matches =
                    db.query(
                            """
                    select w.doc_no,a.id,a.details::text,a.acted_at from maint.work_order w join maint.wo_action a
                      on a.wo_id=w.id and a.actor=w.executor_id and a.action='replace-part'
                    join maint.wo_action b on b.wo_id=w.id and b.id::text=a.details->>'original'
                      and b.action='use' and b.version<a.version
                    where w.id=? and w.equipment_id=? and a.id=? and a.actor=?
                      and w.installation_id::text=a.details->>'installationId'
                      and w.installation_id::text=b.details->>'installationId'
                    """,
                            (r, n) -> {
                                var payload =
                                        WorkSupply.replacement(
                                                json,
                                                r.getObject(2, UUID.class),
                                                json.readValue(
                                                        r.getString(3),
                                                        WorkSupply.SupplyFact.class),
                                                r.getObject(4, java.time.OffsetDateTime.class));
                                if (!payload.equals(request.payload()))
                                    throw WorkOrderService.denied();
                                return new Authorization(
                                        request, u.userId(), u.getUsername(), r.getString(1), null);
                            },
                            request.docId(),
                            request.equipmentId(),
                            request.actionInstanceId(),
                            u.userId());
            if (matches.size() != 1) throw WorkOrderService.denied();
            return matches.getFirst();
        }
        var rows =
                db.query(
                        """
 select w.doc_no,x.action,x.version,x.proof::text,w.pinned->>'MAINT_ACCEPT',x.command::text from maint.wo_execution x
 join maint.work_order w on w.id=x.wo_id
 join maint.wo_asset_source r on r.action_id=x.id and r.equipment_id=w.equipment_id
 where x.actor=? and w.id=? and x.id=? and w.equipment_id=? and r.kind=? and r.payload=?::jsonb
 """,
                        (rs, n) -> {
                            String action = rs.getString(2);
                            var kind =
                                    switch (action) {
                                        case "start" -> WriteKind.USE_STATUS;
                                        case "complete" -> WriteKind.TECH_STATUS;
                                        case "accept" -> WriteKind.EVENT;
                                        default -> throw WorkOrderService.denied();
                                    };
                            if (request.kind() != kind
                                    || !permissions.has(u.userId(), "maint:wo:view")
                                    || (!action.equals("accept")
                                            && !permissions.has(u.userId(), "maint:wo:execute")))
                                throw WorkOrderService.denied();
                            var check =
                                    new WorkEvidence.Check(
                                            request.docId(),
                                            request.equipmentId(),
                                            u.userId(),
                                            rs.getInt(3) - 1,
                                            action,
                                            UUID.fromString(rs.getString(5)),
                                            json.valueToTree(
                                                    json.readValue(
                                                            rs.getString(6),
                                                            WorkOrderService.WorkCommand.class)));
                            var saved = json.readValue(rs.getString(4), WorkEvidence.Proof.class);
                            if (!evidence.getFirst()
                                    .verified(check)
                                    .filter(saved::equals)
                                    .isPresent()) throw WorkOrderService.denied();
                            return new Authorization(
                                    request, u.userId(), u.getUsername(), rs.getString(1), null);
                        },
                        u.userId(),
                        request.docId(),
                        request.actionInstanceId(),
                        request.equipmentId(),
                        request.kind().name(),
                        request.payload().toString());
        if (rows.size() != 1) throw WorkOrderService.denied();
        return rows.getFirst();
    }
}

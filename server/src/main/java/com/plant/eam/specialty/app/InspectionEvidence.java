package com.plant.eam.specialty.app;

import static com.plant.eam.specialty.app.ComplianceStore.*;

import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.specialty.api.Compliance.ComplianceCommand;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.*;

@org.springframework.stereotype.Component
@NoDataScope(reason = "核验检验结果版本、原件实物、办理人、当前权限和任务写范围")
class InspectionEvidence implements EquipmentBusinessSourceProvider {
    private final JdbcTemplate db;
    private final PermissionApi rights;
    private final DataScopeChecker access;
    private final ObjectMapper json;

    InspectionEvidence(
            JdbcTemplate db, PermissionApi rights, DataScopeChecker access, ObjectMapper json) {
        this.db = db;
        this.rights = rights;
        this.access = access;
        this.json = json;
    }

    public String docType() {
        return "COMPLIANCE";
    }

    Request event(UUID id, UUID equipment, UUID action, ComplianceCommand c) {
        var data = new LinkedHashMap<String, Object>();
        data.put("eventType", "INSPECTION");
        data.put("occurredAt", c.date().atStartOfDay(ZONE).toOffsetDateTime().toString());
        data.put("title", "检验记录 · " + c.conclusion());
        data.put("description", c.reportNo());
        return new Request(
                docType(), id, action, equipment, WriteKind.EVENT, json.valueToTree(data));
    }

    public Authorization verify(Request request) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal u)
                || !rights.has(u.userId(), "specialty:compliance:execute")
                || !rights.has(u.userId(), "specialty:compliance:view")) throw denied();
        access.requireWrite(docType(), request.docId());
        return db
                .query(
                        """
            select v.payload,i.item_type from specialty.result_version v
            join specialty.compliance_task t on t.id=v.task_id join specialty.compliance_item i on i.id=t.item_id
            where t.id=? and i.equipment_id=? and v.id=? and v.created_by=? and v.action in ('return','complete')
            and v.revision=t.version
            """,
                        (r, n) -> {
                            if ("METER_VERIFY".equals(r.getString(2))
                                    && !rights.has(u.userId(), "specialty:meter:edit"))
                                throw denied();
                            var actual =
                                    event(
                                            request.docId(),
                                            request.equipmentId(),
                                            request.actionInstanceId(),
                                            json.readValue(
                                                    r.getString(1), ComplianceCommand.class));
                            if (!actual.equals(request)) throw denied();
                            return new Authorization(
                                    actual,
                                    u.userId(),
                                    u.getUsername(),
                                    request.docId().toString(),
                                    null);
                        },
                        request.docId(),
                        request.equipmentId(),
                        request.actionInstanceId(),
                        u.userId())
                .stream()
                .findFirst()
                .orElseThrow(ComplianceStore::denied);
    }
}

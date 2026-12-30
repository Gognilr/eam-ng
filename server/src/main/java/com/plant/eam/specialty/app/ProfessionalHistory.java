package com.plant.eam.specialty.app;

import static com.plant.eam.specialty.app.ComplianceStore.*;
import static com.plant.eam.specialty.domain.ProfessionalRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.ProfessionalModel.*;
import com.plant.eam.specialty.spi.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProfessionalHistory
        implements com.plant.eam.asset.spi.EquipmentBusinessSourceProvider {
    private final ProfessionalStore s;
    private final ComplianceStore store;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final DataScopeChecker scope;

    public ProfessionalHistory(
            ProfessionalStore s,
            ComplianceStore store,
            JdbcTemplate db,
            ObjectMapper json,
            DataScopeChecker scope) {
        this.s = s;
        this.store = store;
        this.db = db;
        this.json = json;
        this.scope = scope;
    }

    public String docType() {
        return ProfessionalStore.DOC;
    }

    public Request event(SpecFile f, UUID revision, String action, SpecInput input) {
        var payload = json.createObjectNode();
        payload.put("eventType", "battery".equals(action) ? "PART_REPLACE" : "INSPECTION");
        payload.put("occurredAt", input.observed.toInstant().toString());
        payload.put("title", ("battery".equals(action) ? "电池更换" : "专业检测") + " · " + f.plan.code);
        payload.put(
                "description",
                "battery".equals(action) ? input.note : Objects.toString(f.report, f.result));
        return new Request(docType(), f.id, revision, f.plan.equipment, WriteKind.EVENT, payload);
    }

    public Authorization verify(Request request) {
        var actor = store.actor();
        var f = s.get(request.docId(), true);
        return db
                .query(
                        """
            select action,input from specialty.professional_entry where doc_id=? and id=? and version=?
            and created_by=? and device_id is not distinct from ?::uuid and action in ('battery','record','recheck','report')
            """,
                        (r, n) -> {
                            var action = r.getString(1);
                            if (!s.may("report".equals(action) ? "NDT" : f.plan.kind, false))
                                throw denied();
                            var actual =
                                    event(
                                            f,
                                            request.actionInstanceId(),
                                            action,
                                            json.readValue(r.getString(2), SpecInput.class));
                            if (!actual.equals(request)) throw denied();
                            return new Authorization(
                                    actual, actor.id(), actor.username(), f.id.toString(), null);
                        },
                        f.id,
                        request.actionInstanceId(),
                        f.version,
                        actor.id(),
                        actor.deviceId())
                .stream()
                .findFirst()
                .orElseThrow(ComplianceStore::denied);
    }
}

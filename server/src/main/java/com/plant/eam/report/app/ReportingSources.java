package com.plant.eam.report.app;

import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.feature.api.FeatureGuardApi;
import com.plant.eam.iam.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.report.api.ReportingSourceApi;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ReportingSources implements ReportingSourceApi {
    private final JdbcTemplate db;
    private final TrialService trial;
    private final PermissionApi rights;
    private final UserScopeApi scopes;
    private final ObjectMapper json;
    private final FeatureGuardApi guard;

    public ReportingSources(
            JdbcTemplate db,
            TrialService trial,
            PermissionApi rights,
            UserScopeApi scopes,
            ObjectMapper json,
            FeatureGuardApi guard) {
        this.db = db;
        this.trial = trial;
        this.rights = rights;
        this.scopes = scopes;
        this.json = json;
        this.guard = guard;
    }

    private boolean object(UUID actor, String type, String right, UUID id) {
        return id == null
                || (right == null || rights.has(actor, right))
                        && scopes.canReadForDelivery(actor, type, id);
    }

    private boolean risk(UUID who, JsonNode body) {
        var t = body.path("target");
        var m = body.path("measure");
        if (!rights.has(who, "sys:person:view")) return false;
        for (String key : List.of("mainOwner", "technicalOwner", "operator")) {
            if (!t.path(key).isString()
                    || !object(who, "ORG_PERSON", null, UUID.fromString(t.path(key).asString())))
                return false;
        }
        return (!t.path("location").isString()
                        || object(
                                who,
                                "ASSET_LOCATION",
                                "asset:location:view",
                                UUID.fromString(t.path("location").asString())))
                && (!t.path("equipment").isString()
                        || object(
                                who,
                                "EQUIPMENT",
                                "asset:equipment:view",
                                UUID.fromString(t.path("equipment").asString())))
                && (!m.path("reference").isString()
                        || object(
                                who,
                                m.path("referenceType").asString(),
                                null,
                                UUID.fromString(m.path("reference").asString())));
    }

    public List<SourceRow> permitted(UUID who, String kind, UUID source) {
        boolean hazard = "HAZARD".equals(kind);
        if (!trial.eligible(who, hazard ? "hazard:hazard:view" : "hazard:risk:view"))
            return List.of();
        if (!hazard && !guard.enabledForWrite("hazard.risk")) return List.of();
        var rows = new ArrayList<SourceRow>();
        var scope = scopes.scopeOf(who, "HAZARD", false);
        String sql =
                switch (kind) {
                    case "HAZARD" ->
                            """
                select id,owner_org_id,doc_no,status,level_code,major,found_at,updated_at,version,equipment_id,location_id,anomaly_id
                from report.v_hazard where (?::uuid is null or id=?) order by updated_at,id
                """;
                    case "RISK" ->
                            """
                select id,owner_org_id,code doc_no,grade level_code,updated_at,version,detail,null::text status,updated_at found_at
                from report.v_risk where (?::uuid is null or id=?) order by updated_at,id
                """;
                    case "RISK_CHECK" ->
                            """
                select c.id,c.owner_org_id,c.code doc_no,c.grade level_code,c.created_at updated_at,r.version,r.detail,c.status,c.window_end found_at
                from report.v_risk_check_record c join report.v_risk r on c.measure_id=r.id where (?::uuid is null or c.id=?) order by updated_at,c.id
                """;
                    default -> throw ReportDesk.missing();
                };
        db.query(
                sql,
                (org.springframework.jdbc.core.RowCallbackHandler)
                        r -> {
                            UUID id = r.getObject("id", UUID.class);
                            if (!scope.includes(r.getObject("owner_org_id", UUID.class))) return;
                            if (hazard) {
                                if (!object(who, "HAZARD", "hazard:hazard:view", id)
                                        || !object(
                                                who,
                                                "EQUIPMENT",
                                                "asset:equipment:view",
                                                r.getObject("equipment_id", UUID.class))
                                        || !object(
                                                who,
                                                "ASSET_LOCATION",
                                                "asset:location:view",
                                                r.getObject("location_id", UUID.class))
                                        || !object(
                                                who,
                                                "INSP_ANOMALY",
                                                "inspection:anomaly:view",
                                                r.getObject("anomaly_id", UUID.class))) return;
                            } else if (!risk(who, json.readTree(r.getString("detail")))
                                    || "RISK_CHECK".equals(kind)
                                            && !object(
                                                    who, "INSP_TASK", "inspection:task:view", id))
                                return;
                            var at = r.getObject("updated_at", OffsetDateTime.class);
                            var fields = new TreeMap<String, String>();
                            fields.put("docNo", r.getString("doc_no"));
                            fields.put("version", r.getString("version"));
                            if (r.getString("level_code") != null)
                                fields.put("levelCode", r.getString("level_code"));
                            if (r.getString("status") != null)
                                fields.put("status", r.getString("status"));
                            fields.put(
                                    "reportedAt",
                                    r.getObject("found_at", OffsetDateTime.class).toString());
                            fields.put("updatedAt", at.toString());
                            rows.add(
                                    new SourceRow(
                                            id,
                                            r.getInt("version"),
                                            at,
                                            Map.copyOf(fields),
                                            r.getObject("owner_org_id", UUID.class),
                                            hazard && r.getBoolean("major")));
                        },
                source,
                source);
        return rows;
    }

    void riskFacts(
            UUID who,
            UUID owner,
            LocalDate month,
            OffsetDateTime cutoff,
            Map<String, com.plant.eam.report.api.TrialApi.Fact> result) {
        var scope = scopes.scopeOf(who, "REPORT", false);
        for (String kind : List.of("RISK", "RISK_CHECK")) {
            if ("RISK".equals(kind) && !YearMonth.from(month).equals(YearMonth.from(cutoff)))
                continue;
            for (var row : permitted(who, kind, null)) {
                if (owner != null && !owner.equals(row.owner()) || row.updated().isAfter(cutoff))
                    continue;
                var fields = row.values();
                var occurred = OffsetDateTime.parse(fields.get("reportedAt"));
                if ("RISK_CHECK".equals(kind)
                        && !YearMonth.from(month)
                                .equals(
                                        YearMonth.from(
                                                occurred.atZoneSameInstant(ReportDesk.ZONE))))
                    continue;
                var fact =
                        new com.plant.eam.report.api.TrialApi.Fact(
                                kind,
                                row.id(),
                                null,
                                row.owner(),
                                null,
                                null,
                                null,
                                fields.get("status"),
                                fields.get("levelCode"),
                                BigDecimal.ONE,
                                occurred,
                                row.updated(),
                                fields.get("docNo"),
                                null);
                if (com.plant.eam.report.domain.Trial.visible(scope, fact))
                    result.putIfAbsent(fact.key(), fact);
            }
        }
    }
}

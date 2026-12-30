package com.plant.eam.specialty.app;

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
import com.plant.eam.specialty.api.SiteEvidenceApi;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class SiteEvidence implements SiteEvidenceApi {
    private final JdbcTemplate db;
    private final ComplianceStore store;
    private final DataScopeChecker scope;
    private final ObjectMapper json;
    private final QualificationApi qualification;

    public SiteEvidence(
            JdbcTemplate db,
            ComplianceStore store,
            DataScopeChecker scope,
            ObjectMapper json,
            QualificationApi qualification) {
        this.db = db;
        this.store = store;
        this.scope = scope;
        this.json = json;
        this.qualification = qualification;
    }

    public Optional<Proof> read(UUID equipment, UUID location, UUID subject, String kind) {
        if (subject == null
                || !scope.canRead("EQUIPMENT", equipment)
                || !scope.canRead("ASSET_LOCATION", location)) return Optional.empty();
        var now = store.now();
        var rows =
                db.query(
                        """
            select id,valid_from,valid_until,evidence from specialty.site_proof
            where equipment_id=? and location_id=? and subject=? and kind=? and withdrawn_at is null
                and valid_from<=? and valid_until>? limit 2
            """,
                        (r, n) ->
                                new Proof(
                                        r.getObject(1, UUID.class),
                                        r.getTimestamp(2).toInstant(),
                                        r.getTimestamp(3).toInstant(),
                                        json.readTree(r.getString(4))),
                        equipment,
                        location,
                        subject,
                        kind,
                        now,
                        now);
        return rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
    }

    public Optional<Proof> authority(UUID equipment, UUID location, String action, String tier) {
        var u = store.actor();
        if (u.deviceId() == null
                || !Set.of("EX_PAD", "EX_PHONE").contains(Objects.toString(u.deviceKind(), "")))
            return Optional.empty();
        var position = read(equipment, location, u.deviceId(), "POSITION").orElse(null);
        if (position == null
                || !u.id().toString().equals(position.facts().path("user").asText())
                || !position.facts().path("explosionProof").asBoolean(false))
            return Optional.empty();
        return read(equipment, location, u.personId(), "AUTH:" + action + ":" + tier)
                .filter(
                        a -> {
                            var f = a.facts();
                            return u.orgUnitId().toString().equals(f.path("postOrg").asText())
                                    && u.id().toString().equals(f.path("account").asText())
                                    && f.path("approved").asBoolean(false)
                                    && f.path("qualification").isTextual()
                                    && qualification.isValid(
                                            u.personId(),
                                            f.path("qualification").asText(),
                                            store.today(),
                                            location);
                        });
    }
}

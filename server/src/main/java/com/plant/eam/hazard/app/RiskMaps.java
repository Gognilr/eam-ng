package com.plant.eam.hazard.app;

import static com.plant.eam.hazard.api.HazardModel.*;
import static com.plant.eam.hazard.api.PreventionModel.*;
import static com.plant.eam.hazard.app.HazardAccess.*;
import static com.plant.eam.hazard.app.PreventionStore.*;
import static com.plant.eam.hazard.domain.GovernanceRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.rule.api.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

@Component
@NoDataScope(reason = "四色图以当前机构隔离，所有区域重新核对位置范围，图件绑定限本次受控登记")
class RiskMaps implements com.plant.eam.file.spi.BusinessFileOwnerProvider, DocScopeApi {
    private static final int MIN_POLYGON_VERTICES = 3;
    private static final int COORDINATE_DIMENSIONS = 2;

    private final PreventionStore s;
    private final ObjectProvider<FileBusinessReferenceApi> refs;
    private final ObjectProvider<FileApi> files;

    RiskMaps(
            PreventionStore s,
            ObjectProvider<FileBusinessReferenceApi> refs,
            ObjectProvider<FileApi> files) {
        this.s = s;
        this.refs = refs;
        this.files = files;
    }

    public String docType() {
        return "RISK_MAP";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        return s
                .db
                .query(
                        "select owner_org_id from hazard.risk_map where id=?",
                        (q, n) ->
                                new DocumentScope(
                                        Set.of(q.getObject(1, UUID.class)),
                                        null,
                                        null,
                                        true,
                                        false,
                                        false),
                        id)
                .stream()
                .findFirst();
    }

    private record Binding(UUID user, UUID id) implements TransactionSynchronization {}

    public boolean canRead(UUID actor, UUID id) {
        try {
            var p = s.actor(false, RISK_VIEW);
            return p.userId().equals(actor)
                    && s.status.isEnabled(RISK)
                    && scopeOf(id).filter(x -> x.orgIds().contains(p.orgUnitId())).isPresent()
                    && read(p) != null;
        } catch (BizException ex) {
            return false;
        }
    }

    public UUID requireWrite(UUID actor, UUID id) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.getSynchronizations()
                        .contains(new Binding(actor, id))
                || !actor.equals(s.actor(false, EDIT).userId())) throw missing();
        return actor;
    }

    private boolean visible(UserPrincipal p, HazardMap map) {
        return s.access.has(p, "asset:location:view")
                && s.access.covers(p, p.orgUnitId(), false)
                && map.areas().stream()
                        .allMatch(
                                a ->
                                        a.location() != null
                                                && s.access.read("ASSET_LOCATION", a.location()));
    }

    HazardMap read(UserPrincipal p) {
        return s
                .db
                .query(
                        "select definition from hazard.risk_map where owner_org_id=?",
                        (q, n) -> s.json.readValue(q.getString(1), HazardMap.class),
                        p.orgUnitId())
                .stream()
                .filter(m -> visible(p, m))
                .findFirst()
                .orElse(null);
    }

    UUID save(UserPrincipal p, HazardMap map) {
        text(map.name());
        check(map.image() != null && map.areas() != null && !map.areas().isEmpty());
        if (!visible(p, map) || !s.access.covers(p, p.orgUnitId(), true)) throw missing();
        for (var area : map.areas()) {
            check(
                    area.polygon() != null
                            && new HashSet<>(area.polygon()).size() >= MIN_POLYGON_VERTICES);
            for (var xy : area.polygon())
                check(
                        xy != null
                                && xy.size() == COORDINATE_DIMENSIONS
                                && xy.stream()
                                        .allMatch(
                                                v ->
                                                        v != null
                                                                && v.signum() >= 0
                                                                && v.compareTo(BigDecimal.ONE)
                                                                        <= 0));
        }
        var old = read(p);
        if (old == null && map.version() != null
                || old != null && !Objects.equals(map.version(), old.version())) throw changed();
        var updated =
                new HazardMap(
                        map.name(), map.image(), map.areas(), old == null ? 0 : old.version() + 1);
        var id =
                old == null
                        ? s.db.queryForObject(
                                """
            insert into hazard.risk_map(owner_org_id,created_by,definition) values(?,?,?::jsonb) returning id
            """,
                                UUID.class,
                                p.orgUnitId(),
                                p.userId(),
                                s.encode(updated))
                        : s
                                .db
                                .queryForList(
                                        """
            update hazard.risk_map set updated_at=?,updated_by=?,definition=?::jsonb,version=version+1
            where owner_org_id=? and version=? returning id
            """,
                                        UUID.class,
                                        s.now(),
                                        p.userId(),
                                        s.encode(updated),
                                        p.orgUnitId(),
                                        map.version())
                                .stream()
                                .findFirst()
                                .orElseThrow(HazardAccess::changed);
        if (old == null || !old.image().equals(map.image())) {
            TransactionSynchronizationManager.registerSynchronization(new Binding(p.userId(), id));
            if (!map.image().equals(refs.getObject().bind(map.image(), docType(), id))
                    || files.getObject().forDocument(docType(), id).stream()
                            .noneMatch(
                                    f ->
                                            map.image().equals(f.id())
                                                    && "PHOTO".equals(f.category())))
                throw missing();
        }
        return id;
    }
}

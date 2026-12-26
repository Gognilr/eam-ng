package com.plant.eam.asset.app;

import com.plant.eam.asset.api.EquipmentOccurrenceApi;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EquipmentOccurrenceService implements EquipmentOccurrenceApi {
    private final JdbcTemplate db;
    private final DataScopeChecker scope;

    public EquipmentOccurrenceService(JdbcTemplate db, DataScopeChecker scope) {
        this.db = db;
        this.scope = scope;
    }

    @Transactional
    public Match require(UUID equipmentId, UUID locationId, OffsetDateTime at) {
        return find(equipmentId, locationId, at)
                .orElseThrow(() -> new BizException(CommonErrors.VERSION_CONFLICT));
    }

    @Transactional
    public java.util.Optional<Match> find(UUID equipmentId, UUID locationId, OffsetDateTime at) {
        scope.requireRead("EQUIPMENT", equipmentId);
        scope.requireRead("ASSET_LOCATION", locationId);
        db.queryForList(
                "select id from asset.equipment where id=? for share", UUID.class, equipmentId);
        db.queryForList(
                "select id from asset.location where id=? for share", UUID.class, locationId);
        var rows =
                db.query(
                        """
 select e.id,l.id,h.id,e.equip_code,l.tag_no,e.owner_org_id,e.specialty_code,e.domain_code,e.use_status
 from asset.install_hist h join asset.equipment e on e.id=h.equipment_id
 join asset.location l on l.id=h.location_id
 where h.location_id=? and h.installed_at<=? and (h.removed_at is null or h.removed_at>?)
 for share of h
 """,
                        (rs, n) ->
                                new Match(
                                        rs.getObject(1, UUID.class),
                                        rs.getObject(2, UUID.class),
                                        rs.getObject(3, UUID.class),
                                        rs.getString(4),
                                        rs.getString(5),
                                        rs.getObject(6, UUID.class),
                                        rs.getString(7),
                                        rs.getString(8),
                                        rs.getString(9)),
                        locationId,
                        at,
                        at);
        if (rows.size() != 1 || !equipmentId.equals(rows.getFirst().equipmentId()))
            return java.util.Optional.empty();
        scope.requireRead("EQUIPMENT", equipmentId);
        scope.requireRead("ASSET_LOCATION", locationId);
        return java.util.Optional.of(rows.getFirst());
    }
}

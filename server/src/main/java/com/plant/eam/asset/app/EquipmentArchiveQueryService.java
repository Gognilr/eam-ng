package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-508：详情自有SQL绑定设备id，EquipmentApi真实三维READ及唯一拥有方在读取前后复核，返回版本/归属与当前回执一致")
public class EquipmentArchiveQueryService implements EquipmentArchiveApi {
    private final JdbcTemplate jdbc;
    private final EquipmentApi equipment;
    private final ObjectMapper mapper;
    private final List<DocScopeApi> ownership;
    private final EquipmentStatusActions actions;

    public EquipmentArchiveQueryService(
            JdbcTemplate jdbc,
            EquipmentApi equipment,
            ObjectMapper mapper,
            List<DocScopeApi> ownership,
            EquipmentStatusActions actions) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.equipment = Objects.requireNonNull(equipment);
        this.mapper = Objects.requireNonNull(mapper);
        this.ownership = List.copyOf(ownership);
        this.actions = Objects.requireNonNull(actions);
    }

    @Override
    @Transactional(readOnly = true)
    public EquipmentArchiveRef get(UUID id) {
        UUID actor = actor();
        parent(actor, id);
        var rows = jdbc.query("select * from asset.equipment where id=?", this::row, id);
        var current = parent(actor, id);
        if (rows.size() != 1) throw missing();
        var row = rows.getFirst();
        if (!id.equals(row.id())) throw denied();
        if (row.version() != current.version()
                || !Objects.equals(row.ownerOrgId(), current.ownerOrgId())
                || !Objects.equals(row.classId(), current.classId())
                || !Objects.equals(row.domainCode(), current.domainCode())
                || !Objects.equals(row.specialtyCode(), current.specialtyCode())
                || !Objects.equals(row.useStatus(), current.useStatus())
                || !Objects.equals(row.techStatus(), current.techStatus())) throw missing();
        row = row.withActions(actions.actions(actor, current));
        if (!current.equals(parent(actor, id))) throw missing();
        sameActor(actor);
        return row;
    }

    private EquipmentRef parent(UUID actor, UUID id) {
        sameActor(actor);
        if (id == null) throw missing();
        int matches = 0;
        for (var provider : ownership) {
            if ("EQUIPMENT".equals(provider.docType())) matches++;
            sameActor(actor);
        }
        if (matches != 1) throw denied();
        var result = equipment.get(id);
        sameActor(actor);
        if (result == null || !id.equals(result.id())) throw denied();
        return result;
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p.userId();
    }

    private void sameActor(UUID actor) {
        if (!actor.equals(actor())) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private EquipmentArchiveRef row(ResultSet rs, int index) throws SQLException {
        String json = rs.getString("attrs");
        return new EquipmentArchiveRef(
                rs.getObject("id", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("created_by", UUID.class),
                rs.getObject("updated_at", OffsetDateTime.class),
                rs.getObject("updated_by", UUID.class),
                rs.getInt("version"),
                rs.getLong("sync_seq"),
                rs.getString("equip_code"),
                rs.getString("name"),
                rs.getObject("class_id", UUID.class),
                rs.getString("specialty_code"),
                rs.getString("domain_code"),
                rs.getObject("location_id", UUID.class),
                rs.getString("tag_no"),
                rs.getObject("owner_org_id", UUID.class),
                rs.getObject("unit_id", UUID.class),
                rs.getObject("manufacturer_id", UUID.class),
                rs.getObject("model_id", UUID.class),
                rs.getString("serial_no"),
                rs.getObject("manufacture_date", LocalDate.class),
                rs.getObject("commission_date", LocalDate.class),
                rs.getString("use_status"),
                rs.getString("tech_status"),
                rs.getString("criticality"),
                rs.getObject("criticality_at", OffsetDateTime.class),
                rs.getBoolean("special_equipment"),
                rs.getString("se_kind_code"),
                rs.getString("se_catalog_code"),
                rs.getString("asset_category_code"),
                rs.getString("fin_asset_no"),
                rs.getString("design_tag_no"),
                (Integer) rs.getObject("dynamic_seal_count"),
                (Integer) rs.getObject("static_seal_count"),
                rs.getBoolean("usage_blocked"),
                rs.getString("usage_block_reason"),
                rs.getBoolean("running"),
                rs.getBigDecimal("cumulative_runtime_hours"),
                rs.getObject("last_run_event_at", OffsetDateTime.class),
                json == null ? null : mapper.readTree(json),
                rs.getObject("attr_version_id", UUID.class),
                rs.getObject("qr_printed_at", OffsetDateTime.class),
                rs.getString("remark"),
                List.of());
    }
}

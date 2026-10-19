package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-507：维护GET用真实edit权限及唯一EQUIPMENT归属SPI，父设备READ在自有子表SQL前后复核；绑定父id和子表码")
public class EquipmentSubRowQueryService implements EquipmentSubRowApi {
    // hardcode-ok: B01子表编码数据库容量。
    private static final int CODE_LIMIT = 64;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final DataScopeChecker access;
    private final List<DocScopeApi> ownership;
    private final ObjectMapper mapper;

    public EquipmentSubRowQueryService(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            DataScopeChecker access,
            List<DocScopeApi> ownership,
            ObjectMapper mapper) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.permissions = Objects.requireNonNull(permissions);
        this.access = Objects.requireNonNull(access);
        this.ownership = List.copyOf(ownership);
        this.mapper = Objects.requireNonNull(mapper);
    }

    @Override
    @Transactional(readOnly = true)
    public List<EquipmentSubRowRef> list(UUID equipmentId, String subtableCode) {
        UUID actor = actor();
        parent(actor, equipmentId);
        if (subtableCode == null || subtableCode.isBlank() || subtableCode.length() > CODE_LIMIT)
            throw new BizException(CommonErrors.BAD_REQUEST);
        var rows =
                jdbc.query(
                        """
                        select r.* from asset.equipment_sub_row r
                        left join lateral (
                            select h.id from asset.equipment_sub_revision h
                            where h.equipment_id=r.equipment_id and h.subtable_code=r.subtable_code
                            order by h.revision_no desc limit 1
                        ) current_revision on true
                        where r.equipment_id=? and r.subtable_code=?
                            and (r.revision_id=current_revision.id
                                or (r.revision_id is null and current_revision.id is null))
                        order by r.row_no,r.id
                        """,
                        this::row,
                        equipmentId,
                        subtableCode);
        parent(actor, equipmentId);
        for (var row : rows) {
            if (!equipmentId.equals(row.equipmentId()) || !subtableCode.equals(row.subtableCode()))
                throw denied();
        }
        check(actor);
        return List.copyOf(rows);
    }

    private void parent(UUID actor, UUID id) {
        check(actor);
        if (id == null) throw new BizException(CommonErrors.NOT_FOUND);
        int matches = 0;
        for (var provider : ownership) {
            if ("EQUIPMENT".equals(provider.docType())) matches++;
            check(actor);
        }
        if (matches != 1) throw denied();
        access.requireRead("EQUIPMENT", id);
        check(actor);
    }

    private void check(UUID expected) {
        if (!expected.equals(actor()) || !permissions.has(expected, "asset:equipment:edit"))
            throw denied();
        if (!expected.equals(actor())) throw denied();
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || user.userId() == null)
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return user.userId();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private EquipmentSubRowRef row(ResultSet rs, int index) throws SQLException {
        return new EquipmentSubRowRef(
                rs.getObject("id", UUID.class),
                rs.getObject("equipment_id", UUID.class),
                rs.getString("subtable_code"),
                rs.getInt("row_no"),
                mapper.readTree(rs.getString("data")),
                rs.getObject("attr_version_id", UUID.class),
                rs.getInt("version"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("created_by", UUID.class),
                rs.getObject("updated_at", OffsetDateTime.class),
                rs.getObject("updated_by", UUID.class));
    }
}

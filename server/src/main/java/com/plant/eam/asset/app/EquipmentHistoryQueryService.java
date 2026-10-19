package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.PageResult;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.common.security.UserPrincipal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-506：父设备经EquipmentApi真实权限及三维对象范围在计数/分页前后复核，SQL绑定父id；只读asset自有履历")
public class EquipmentHistoryQueryService implements EquipmentHistoryApi {
    @Override
    @Transactional(readOnly = true)
    public PageResult<EquipmentInstallationRef> installations(
            UUID equipmentId, int page, int size) {
        // 规格：B01第9节/Q-527，历史范围随父设备，原安装位置和来源不得重挂。
        UUID actor = actor();
        var before = parent(actor, equipmentId);
        if (page < 1 || size < 1 || size > SIZE_LIMIT)
            throw new BizException(CommonErrors.BAD_REQUEST);
        Long total = installationCount(equipmentId);
        if (!before.equals(parent(actor, equipmentId))) throw missing();
        var rows = installationRows(equipmentId, page, size);
        if (!before.equals(parent(actor, equipmentId))) throw missing();
        if (total == null || total < rows.size()) throw denied();
        for (var row : rows) {
            if (!equipmentId.equals(row.equipmentId())) throw denied();
        }
        if (!total.equals(installationCount(equipmentId))
                || !rows.equals(installationRows(equipmentId, page, size))) throw missing();
        if (!before.equals(parent(actor, equipmentId))) throw missing();
        sameActor(actor);
        return new PageResult<>(rows, total, page, size);
    }

    private Long installationCount(UUID equipmentId) {
        return jdbc.queryForObject(
                "select count(*) from asset.install_hist where equipment_id=?",
                Long.class,
                equipmentId);
    }

    private List<EquipmentInstallationRef> installationRows(UUID equipmentId, int page, int size) {
        return jdbc.query(
                "select * from asset.install_hist where equipment_id=? order by installed_at desc,id desc limit ? offset ?",
                (rs, n) -> {
                    String installed = rs.getString("install_source"),
                            removed = rs.getString("remove_source");
                    return new EquipmentInstallationRef(
                            rs.getObject("id", UUID.class),
                            rs.getObject("equipment_id", UUID.class),
                            rs.getObject("location_id", UUID.class),
                            rs.getObject("installed_at", java.time.OffsetDateTime.class),
                            rs.getObject("removed_at", java.time.OffsetDateTime.class),
                            installed == null ? null : mapper.readTree(installed),
                            removed == null ? null : mapper.readTree(removed),
                            rs.getObject("created_at", java.time.OffsetDateTime.class));
                },
                equipmentId,
                size,
                ((long) page - 1) * size);
    }

    private BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    // hardcode-ok: 04分页协议固定容量。
    private static final int SIZE_LIMIT = 500;
    // hardcode-ok: B01第3.4节固定事件类型骨架，不是可配置专属record_type_code。
    private static final Set<String> EVENT_TYPES =
            Set.of(
                    "INSTALL",
                    "REMOVE",
                    "USE_STATUS",
                    "TECH_STATUS",
                    "TRANSFER",
                    "SEAL",
                    "UNSEAL",
                    "SCRAP",
                    "REPAIR",
                    "PART_REPLACE",
                    "PM",
                    "INSPECTION",
                    "MODIFICATION",
                    "OUTSOURCE_OUT",
                    "OUTSOURCE_BACK",
                    "CUSTOM");
    private final JdbcTemplate jdbc;
    private final EquipmentApi equipment;
    private final ObjectMapper mapper;
    private final EquipmentEventActions actions;

    public EquipmentHistoryQueryService(
            JdbcTemplate jdbc,
            EquipmentApi equipment,
            ObjectMapper mapper,
            EquipmentEventActions actions) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.equipment = Objects.requireNonNull(equipment);
        this.mapper = Objects.requireNonNull(mapper);
        this.actions = Objects.requireNonNull(actions);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<EquipmentEventRef> timeline(
            UUID equipmentId, String eventType, int page, int size) {
        UUID actor = actor();
        parent(actor, equipmentId);
        if (page < 1
                || size < 1
                || size > SIZE_LIMIT
                || (eventType != null && !EVENT_TYPES.contains(eventType)))
            throw new BizException(CommonErrors.BAD_REQUEST);
        Long total =
                jdbc.queryForObject(
                        "select count(*) from asset.equipment_event where equipment_id=? and (?::varchar is null or event_type=?)",
                        Long.class,
                        equipmentId,
                        eventType,
                        eventType);
        parent(actor, equipmentId);
        var rows =
                jdbc.query(
                        "select * from asset.equipment_event where equipment_id=? and (?::varchar is null or event_type=?) order by occurred_at desc,id desc limit ? offset ?",
                        this::row,
                        equipmentId,
                        eventType,
                        eventType,
                        size,
                        ((long) page - 1) * size);
        var current = parent(actor, equipmentId);
        if (total == null || total < rows.size()) throw denied();
        for (var row : rows) {
            if (!equipmentId.equals(row.equipmentId())
                    || (eventType != null && !eventType.equals(row.eventType()))) throw denied();
        }
        sameActor(actor);
        var result =
                rows.stream()
                        .map(row -> row.withActions(actions.actions(actor, current, row)))
                        .toList();
        parent(actor, equipmentId);
        return new PageResult<>(result, total, page, size);
    }

    private EquipmentRef parent(UUID actor, UUID id) {
        sameActor(actor);
        if (id == null) throw new BizException(CommonErrors.NOT_FOUND);
        var parent = equipment.get(id);
        sameActor(actor);
        if (parent == null || !id.equals(parent.id())) throw denied();
        return parent;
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

    private void sameActor(UUID expected) {
        if (!expected.equals(actor())) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private EquipmentEventRef row(ResultSet rs, int index) throws SQLException {
        return EquipmentEventRows.read(rs, mapper);
    }
}

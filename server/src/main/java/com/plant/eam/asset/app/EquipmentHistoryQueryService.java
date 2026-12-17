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
        for (var row : rows) {
            if (!equipmentId.equals(row.equipmentId())
                    || (eventType != null && !eventType.equals(row.eventType()))) throw denied();
        }
        sameActor(actor);
        var result =
                rows.stream()
                        .map(row -> row.withActions(actions.actions(actor, current, row)))
                        .toList();
        // 04 分页 / Q-506、514：动作判定期间可能追加或作废履历。只复读当前页的
        // 主键/版本/作废位和同一快照的总数，不再读取大字段，不锁写方。
        var proof = timelineReceipt(equipmentId, eventType, page, size);
        var latest = parent(actor, equipmentId);
        if (!current.equals(latest)
                || !rows.stream().map(EventRevision::of).toList().equals(proof.items())) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        return new PageResult<>(result, proof.total(), page, size);
    }

    private record EventRevision(UUID id, int version, boolean voided) {
        static EventRevision of(EquipmentEventRef row) {
            return new EventRevision(row.id(), row.version(), row.voided());
        }
    }

    private PageResult<EventRevision> timelineReceipt(
            UUID equipmentId, String eventType, int page, int size) {
        return jdbc.query(
                """
                with matched as not materialized (
                    select id,version,voided,occurred_at from asset.equipment_event
                    where equipment_id=? and (?::varchar is null or event_type=?)
                )
                select n.total,w.id,w.version,w.voided
                from (select count(*) as total from matched) n
                left join (select * from matched order by occurred_at desc,id desc limit ? offset ?) w on true
                order by w.occurred_at desc,w.id desc
                """,
                rs -> {
                    if (!rs.next()) throw denied();
                    long total = rs.getLong("total");
                    var revisions = new ArrayList<EventRevision>();
                    do {
                        UUID id = rs.getObject("id", UUID.class);
                        if (id != null) {
                            revisions.add(
                                    new EventRevision(
                                            id, rs.getInt("version"), rs.getBoolean("voided")));
                        }
                    } while (rs.next());
                    return new PageResult<>(revisions, total, page, size);
                },
                equipmentId,
                eventType,
                eventType,
                size,
                ((long) page - 1) * size);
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

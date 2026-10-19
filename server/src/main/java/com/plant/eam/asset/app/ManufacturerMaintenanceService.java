package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.lifecycle.api.ActionInfo;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "Q-452已确认制造商是全厂共享公开目录；Q-461可信身份及独立asset:model:edit权限每次读取与写入前后复核，不输出型号/设备数据")
public class ManufacturerMaintenanceService {
    // hardcode-ok: B01数据库/接口字段容量，不是业务策略。
    private static final int NAME_LIMIT = 200, SHORT_LIMIT = 50, TEXT_LIMIT = 300;
    // hardcode-ok: 04接口分页协议容量。
    private static final int PAGE_SIZE_LIMIT = 500;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final AuditApi audit;
    private final Clock clock;
    private final Ids ids;

    public ManufacturerMaintenanceService(
            JdbcTemplate jdbc, PermissionApi permissions, AuditApi audit, Clock clock, Ids ids) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.permissions = Objects.requireNonNull(permissions);
        this.audit = Objects.requireNonNull(audit);
        this.clock = Objects.requireNonNull(clock);
        this.ids = Objects.requireNonNull(ids);
    }

    @Transactional(readOnly = true)
    public ManufacturerView get(UUID id) {
        var actor = actor();
        check(actor);
        var result = row(id, false);
        check(actor);
        return result;
    }

    @Transactional(readOnly = true)
    public PageResult<ManufacturerView> list(int page, int size) {
        var actor = actor();
        check(actor);
        if (page < 1 || size < 1 || size > PAGE_SIZE_LIMIT) throw bad();
        Long total = jdbc.queryForObject("select count(*) from asset.manufacturer", Long.class);
        check(actor);
        var items =
                jdbc.query(
                        "select * from asset.manufacturer order by name,id limit ? offset ?",
                        this::map,
                        size,
                        ((long) page - 1) * size);
        check(actor);
        return new PageResult<>(items, Objects.requireNonNull(total), page, size);
    }

    @Transactional
    public ManufacturerView create(ManufacturerCreateRequest request) {
        var actor = actor();
        check(actor);
        if (request == null) throw bad();
        validate(
                request.name(),
                request.shortName(),
                request.country(),
                request.contact(),
                request.remark());
        unique(request.name(), null);
        check(actor);
        UUID id = ids.newId();
        try {
            jdbc.update(
                    "insert into asset.manufacturer(id,name,short_name,country,contact,remark,created_by,created_at) values(?,?,?,?,?,?,?,?)",
                    id,
                    request.name(),
                    request.shortName(),
                    request.country(),
                    request.contact(),
                    request.remark(),
                    actor.userId(),
                    OffsetDateTime.now(clock));
        } catch (DataIntegrityViolationException failure) {
            throw uniqueFailure(failure);
        }
        check(actor);
        var after = row(id, false);
        log(actor, id, "create", Map.of("after", snapshot(after)));
        check(actor);
        return after;
    }

    @Transactional
    public ManufacturerView update(UUID id, ManufacturerUpdateRequest request) {
        var actor = actor();
        check(actor);
        var before = row(id, true);
        check(actor);
        if (request == null) throw bad();
        version(before, request.version());
        validate(
                request.name(),
                request.shortName(),
                request.country(),
                request.contact(),
                request.remark());
        unique(request.name(), id);
        check(actor);
        try {
            int count =
                    jdbc.update(
                            "update asset.manufacturer set name=?,short_name=?,country=?,contact=?,remark=?,updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                            request.name(),
                            request.shortName(),
                            request.country(),
                            request.contact(),
                            request.remark(),
                            OffsetDateTime.now(clock),
                            actor.userId(),
                            id,
                            request.version());
            if (count != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        } catch (DataIntegrityViolationException failure) {
            throw uniqueFailure(failure);
        }
        check(actor);
        var after = row(id, false);
        log(actor, id, "update", Map.of("before", snapshot(before), "after", snapshot(after)));
        check(actor);
        return after;
    }

    @Transactional
    public ManufacturerView status(UUID id, Integer version, boolean enabled, String reason) {
        var actor = actor();
        check(actor);
        var before = row(id, true);
        check(actor);
        version(before, version);
        text(reason, TEXT_LIMIT, true);
        if (before.enabled() == enabled)
            throw new BizException(AssetErrors.MANUFACTURER_ACTION_INVALID);
        check(actor);
        int count =
                jdbc.update(
                        "update asset.manufacturer set enabled=?,version=version+1,updated_at=?,updated_by=? where id=? and version=?",
                        enabled,
                        OffsetDateTime.now(clock),
                        actor.userId(),
                        id,
                        version);
        if (count != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        check(actor);
        var after = row(id, false);
        log(
                actor,
                id,
                enabled ? "enable" : "disable",
                Map.of("before", before.enabled(), "after", enabled, "reason", reason));
        check(actor);
        return after;
    }

    private ManufacturerView row(UUID id, boolean lock) {
        if (id == null) throw new BizException(CommonErrors.NOT_FOUND);
        var found =
                lock
                        ? jdbc.query(
                                "select * from asset.manufacturer where id=? for update",
                                this::map,
                                id)
                        : jdbc.query("select * from asset.manufacturer where id=?", this::map, id);
        if (found.isEmpty()) throw new BizException(CommonErrors.NOT_FOUND);
        return found.getFirst();
    }

    private ManufacturerView map(ResultSet rs, int index) throws SQLException {
        boolean enabled = rs.getBoolean("enabled");
        return new ManufacturerView(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getString("short_name"),
                rs.getString("country"),
                rs.getString("contact"),
                rs.getString("remark"),
                enabled,
                rs.getInt("version"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("created_by", UUID.class),
                rs.getObject("updated_at", OffsetDateTime.class),
                rs.getObject("updated_by", UUID.class),
                List.of(
                        new ActionInfo("edit", "edit", "修改", false),
                        new ActionInfo(
                                enabled ? "disable" : "enable",
                                enabled ? "disable" : "enable",
                                enabled ? "停用" : "启用",
                                true)));
    }

    private void unique(String name, UUID id) {
        var found =
                jdbc.query(
                        "select id from asset.manufacturer where name=?",
                        (rs, n) -> rs.getObject("id", UUID.class),
                        name);
        if (found.stream().anyMatch(existing -> !existing.equals(id)))
            throw new BizException(AssetErrors.MANUFACTURER_DUPLICATE);
    }

    private RuntimeException uniqueFailure(DataIntegrityViolationException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            if (cause instanceof SQLException sql && "23505".equals(sql.getSQLState()))
                return new BizException(AssetErrors.MANUFACTURER_DUPLICATE);
        return failure;
    }

    private Map<String, Object> snapshot(ManufacturerView row) {
        var values = new LinkedHashMap<String, Object>();
        values.put("name", row.name());
        values.put("shortName", row.shortName());
        values.put("country", row.country());
        values.put("contact", row.contact());
        values.put("remark", row.remark());
        values.put("version", row.version());
        return values;
    }

    private void log(UserPrincipal actor, UUID id, String action, Map<String, Object> values) {
        check(actor);
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.manufacturer." + action,
                                "asset",
                                "ASSET_MANUFACTURER",
                                id,
                                actor.userId(),
                                actor.getUsername(),
                                "维护共享制造商目录",
                                values))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        check(actor);
    }

    private void version(ManufacturerView before, Integer version) {
        if (version == null || version < 0) throw bad();
        if (before.version() != version) throw new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private void validate(
            String name, String shortName, String country, String contact, String remark) {
        text(name, NAME_LIMIT, true);
        text(shortName, SHORT_LIMIT, false);
        text(country, SHORT_LIMIT, false);
        text(contact, TEXT_LIMIT, false);
        text(remark, TEXT_LIMIT, false);
    }

    private void text(String value, int max, boolean required) {
        if ((required && (value == null || value.isBlank()))
                || (value != null && value.length() > max)) throw bad();
    }

    private BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    private UserPrincipal actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p;
    }

    private void check(UserPrincipal actor) {
        if (!actor.userId().equals(actor().userId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        if (!permissions.has(actor.userId(), "asset:model:edit"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        if (!actor.userId().equals(actor().userId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }
}

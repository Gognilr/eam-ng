package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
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
@NoDataScope(reason = "Q-446：部位绑定分类，可信身份及独立写范围在分类行锁后、写前和读回时复核")
public class ClassPartMaintenanceService {
    // hardcode-ok: 主数据标准第5节固定专业→大类→子类三层骨架，B01部位所属子类。
    private static final int LEAF_CLASS_LEVEL = 3;
    private final JdbcTemplate jdbc;
    private final ClassificationApi classifications;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final AuditApi audit;
    private final Clock clock;
    private final Ids ids;
    private final ClassificationCatalogAvailability catalogs;

    public ClassPartMaintenanceService(
            JdbcTemplate jdbc,
            ClassificationApi classifications,
            PermissionApi permissions,
            UserScopeApi scopes,
            AuditApi audit,
            Clock clock,
            Ids ids,
            ClassificationCatalogAvailability catalogs) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.classifications = Objects.requireNonNull(classifications);
        this.permissions = Objects.requireNonNull(permissions);
        this.scopes = Objects.requireNonNull(scopes);
        this.audit = Objects.requireNonNull(audit);
        this.clock = Objects.requireNonNull(clock);
        this.ids = Objects.requireNonNull(ids);
        this.catalogs = Objects.requireNonNull(catalogs);
    }

    @Transactional(readOnly = true)
    public ClassPartView get(UUID classId, UUID id) {
        var actor = actor();
        var parent = parent(actor, classId, false);
        var part = part(classId, id, false);
        var current = parent(actor, classId, false);
        return view(actor, current, part);
    }

    @Transactional
    public ClassPartView create(UUID classId, ClassPartCreateRequest request) {
        var actor = actor();
        var parent = lock(actor, classId);
        if (request == null) throw bad();
        text(request.code(), 40);
        text(request.name(), 100);
        if (request.sort() == null) throw bad();
        if (!parent.enabled()) throw invalid();
        ClassificationAvailability.requireEnabled(jdbc, classId, true);
        catalogs.requireEnabled(parent);
        UUID id = ids.newId();
        // 分类行锁串行化同分类新增；先检查重名，数据库唯一约束仍是最终兜底。
        if (!jdbc.query(
                        "select id from asset.class_part where class_id=? and code=?",
                        (rs, n) -> rs.getObject("id", UUID.class),
                        classId,
                        request.code())
                .isEmpty()) throw new BizException(AssetErrors.CLASS_PART_DUPLICATE);
        parent(actor, classId, true);
        try {
            jdbc.update(
                    "insert into asset.class_part(id,class_id,code,name,sort,created_by,created_at) values(?,?,?,?,?,?,?)",
                    id,
                    classId,
                    request.code(),
                    request.name(),
                    request.sort(),
                    actor.userId(),
                    OffsetDateTime.now(clock));
        } catch (DataIntegrityViolationException e) {
            if (e.getRootCause() instanceof SQLException sql && "23505".equals(sql.getSQLState()))
                throw new BizException(AssetErrors.CLASS_PART_DUPLICATE);
            throw e;
        }
        var added = part(classId, id, false);
        log(actor, id, "create", Map.of("after", added));
        ClassificationAvailability.requireEnabled(jdbc, classId, true);
        catalogs.requireEnabled(parent(actor, classId, true));
        return finish(actor, classId, id);
    }

    @Transactional
    public ClassPartView update(UUID classId, UUID id, ClassPartUpdateRequest request) {
        var actor = actor();
        lock(actor, classId);
        var old = part(classId, id, true);
        if (request == null) throw bad();
        version(old, request.version());
        text(request.name(), 100);
        if (request.sort() == null) throw bad();
        parent(actor, classId, true);
        changed(
                jdbc.update(
                        "update asset.class_part set name=?,sort=?,updated_by=?,updated_at=?,version=version+1 where class_id=? and id=? and version=?",
                        request.name(),
                        request.sort(),
                        actor.userId(),
                        OffsetDateTime.now(clock),
                        classId,
                        id,
                        request.version()));
        log(actor, id, "update", Map.of("before", old, "after", part(classId, id, false)));
        return finish(actor, classId, id);
    }

    @Transactional
    public ClassPartView status(
            UUID classId, UUID id, Integer version, boolean enabled, String reason) {
        var actor = actor();
        var parent = lock(actor, classId);
        var old = part(classId, id, true);
        version(old, version);
        text(reason, 300);
        if (old.enabled() == enabled || (enabled && !parent.enabled())) throw invalid();
        if (enabled) ClassificationAvailability.requireEnabled(jdbc, classId, true);
        if (enabled) catalogs.requireEnabled(parent);
        parent(actor, classId, true);
        changed(
                jdbc.update(
                        "update asset.class_part set enabled=?,updated_by=?,updated_at=?,version=version+1 where class_id=? and id=? and version=?",
                        enabled,
                        actor.userId(),
                        OffsetDateTime.now(clock),
                        classId,
                        id,
                        version));
        log(
                actor,
                id,
                enabled ? "enable" : "disable",
                Map.of("reason", reason, "before", old, "after", part(classId, id, false)));
        if (enabled) ClassificationAvailability.requireEnabled(jdbc, classId, true);
        if (enabled) catalogs.requireEnabled(parent(actor, classId, true));
        return finish(actor, classId, id);
    }

    private ClassificationRef lock(UserPrincipal actor, UUID classId) {
        parent(actor, classId, true);
        // 规格：B01部位维护Q-446。分类锁与将来的分类维护共享，锁等待后必须重新授权。
        ClassificationAvailability.lock(jdbc, classifications, classId);
        var current = parent(actor, classId, true);
        if (current.level() != LEAF_CLASS_LEVEL)
            throw new BizException(AssetErrors.CLASSIFICATION_INPUT_INVALID);
        return current;
    }

    private ClassPartView finish(UserPrincipal actor, UUID classId, UUID id) {
        parent(actor, classId, true);
        var result = get(classId, id);
        parent(actor, classId, true);
        return result;
    }

    private ClassificationRef parent(UserPrincipal actor, UUID id, boolean write) {
        same(actor);
        if (!permissions.has(actor.userId(), "asset:class:view")
                || (write && !permissions.has(actor.userId(), "asset:class:edit")))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        if (id == null) throw new BizException(CommonErrors.NOT_FOUND);
        var parent = classifications.get(id);
        same(actor);
        if (parent == null || !id.equals(parent.id()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        if (write && !includes(scope(actor), parent))
            throw new BizException(CommonErrors.NOT_FOUND);
        if (!permissions.has(actor.userId(), "asset:class:view")
                || (write && !permissions.has(actor.userId(), "asset:class:edit")))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        same(actor);
        return parent;
    }

    private ClassPartRef part(UUID classId, UUID id, boolean lock) {
        // 两种固定SQL，不插入客户端标识或排序表达式。
        String sql =
                lock
                        ? "select id,class_id,code,name,sort,enabled,version from asset.class_part where class_id=? and id=? for update"
                        : "select id,class_id,code,name,sort,enabled,version from asset.class_part where class_id=? and id=?";
        var rows = jdbc.query(sql, this::row, classId, id);
        if (rows.isEmpty()) throw new BizException(CommonErrors.NOT_FOUND);
        return rows.getFirst();
    }

    private ClassPartRef row(ResultSet rs, int n) throws SQLException {
        return new ClassPartRef(
                rs.getObject("id", UUID.class),
                rs.getObject("class_id", UUID.class),
                rs.getString("code"),
                rs.getString("name"),
                rs.getInt("sort"),
                rs.getBoolean("enabled"),
                rs.getInt("version"));
    }

    private ClassPartView view(UserPrincipal actor, ClassificationRef parent, ClassPartRef part) {
        var actions = new ArrayList<ActionInfo>();
        same(actor);
        if (parent.level() == LEAF_CLASS_LEVEL
                && permissions.has(actor.userId(), "asset:class:edit")
                && includes(scope(actor), parent)
                && permissions.has(actor.userId(), "asset:class:edit")) {
            actions.add(new ActionInfo("edit", "修改部位", "修改部位", false));
            if (part.enabled()) actions.add(new ActionInfo("disable", "停用部位", "停用部位", true));
            else if (parent.enabled()
                    && catalogs.available(parent)
                    && ClassificationAvailability.enabled(jdbc, parent.id(), true))
                actions.add(new ActionInfo("enable", "启用部位", "启用部位", true));
        }
        parent(actor, parent.id(), false);
        return new ClassPartView(part, actions);
    }

    private ScopeFilter scope(UserPrincipal actor) {
        same(actor);
        var scope = scopes.scopeOf(actor.userId(), "ASSET_CLASS", true);
        same(actor);
        if (scope == null
                || !actor.userId().equals(scope.userId())
                || !"ASSET_CLASS".equals(scope.docType()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return scope;
    }

    private boolean includes(ScopeFilter filter, ClassificationRef parent) {
        var ownership =
                new DocumentScope(
                        Set.of(), parent.specialtyCode(), parent.domainCode(), false, true, true);
        return filter.grants().stream().anyMatch(g -> g.includesDocument(ownership));
    }

    private UserPrincipal actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p;
    }

    private void same(UserPrincipal actor) {
        if (!actor.userId().equals(actor().userId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private void log(UserPrincipal actor, UUID id, String action, Object detail) {
        same(actor);
        UUID recordId =
                audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.class-part." + action,
                                "asset",
                                "ASSET_CLASS_PART",
                                id,
                                actor.userId(),
                                actor.getUsername(),
                                "维护分类部位",
                                detail));
        if (recordId == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
    }

    private void version(ClassPartRef part, Integer version) {
        if (version == null || version < 0) throw bad();
        if (part.version() != version) throw new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private void changed(int rows) {
        if (rows != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private void text(String value, int max) {
        if (value == null || value.isBlank() || value.length() > max) throw bad();
    }

    private BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    private BizException invalid() {
        return new BizException(AssetErrors.CLASS_PART_ACTION_INVALID);
    }
}

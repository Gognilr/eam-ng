package com.plant.eam.asset.app;

import com.plant.eam.asset.api.ClassificationApi;
import com.plant.eam.asset.api.ClassificationRef;
import com.plant.eam.asset.api.ClassificationUpdateRequest;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "Q-454/Q-487：分类维护锁前后/审计后核可信身份及独立WRITE；新种类引用经config API，保留结构及历史")
public class ClassificationMaintenanceService {
    // hardcode-ok: B01启停原因的接口容量，不是可配置业务阈值。
    private static final int MAX_REASON_LENGTH = 300;
    // hardcode-ok: B01分类名称列的接口容量，不是可配置业务策略。
    private static final int MAX_NAME_LENGTH = 100;
    // hardcode-ok: 主数据标准第5节固定三级子类骨架。
    private static final int LEAF_LEVEL = 3;
    private final JdbcTemplate jdbc;
    private final ClassificationApi classes;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final AuditApi audit;
    private final Clock clock;
    private final ClassificationCatalogAvailability catalogs;

    public ClassificationMaintenanceService(
            JdbcTemplate jdbc,
            ClassificationApi classes,
            PermissionApi permissions,
            UserScopeApi scopes,
            AuditApi audit,
            Clock clock,
            ClassificationCatalogAvailability catalogs) {
        this.jdbc = jdbc;
        this.classes = classes;
        this.permissions = permissions;
        this.scopes = scopes;
        this.audit = audit;
        this.clock = clock;
        this.catalogs = java.util.Objects.requireNonNull(catalogs);
    }

    @Transactional
    public ClassificationRef update(UUID id, ClassificationUpdateRequest request) {
        var actor = actor();
        check(actor, id);
        if (request != null && request.policyProvided())
            ClassificationAvailability.lock(jdbc, classes, id);
        var locked =
                jdbc.query(
                        "select id from asset.equip_class where id=? for update",
                        (rs, n) -> rs.getObject("id", UUID.class),
                        id);
        if (locked.isEmpty()) throw new BizException(CommonErrors.NOT_FOUND);
        var before = check(actor, id);
        if (request == null
                || request.version() == null
                || request.version() < 0
                || request.name() == null
                || request.name().isBlank()
                || request.name().length() > MAX_NAME_LENGTH
                || request.sort() == null) throw new BizException(CommonErrors.BAD_REQUEST);
        if (before.version() != request.version())
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        if (request.policyProvided() && before.level() != LEAF_LEVEL)
            throw new BizException(
                    com.plant.eam.asset.domain.AssetErrors.CLASSIFICATION_ACTION_INVALID);
        String prefix = request.tagPrefixProvided() ? request.getTagPrefix() : before.tagPrefix();
        String criticality =
                request.forceCriticalityProvided()
                        ? request.getForceCriticality()
                        : before.forceCriticality();
        String kind =
                request.defaultSeKindProvided()
                        ? request.getDefaultSeKind()
                        : before.defaultSeKind();
        boolean newKind =
                request.defaultSeKindProvided()
                        && kind != null
                        && !Objects.equals(kind, before.defaultSeKind());
        policyReference(actor, before, kind, newKind);
        check(actor, id);
        int changed =
                jdbc.update(
                        "update asset.equip_class set name=?,sort=?,tag_prefix=?,force_criticality=?,default_se_kind=?,version=version+1,updated_by=?,updated_at=? where id=? and version=?",
                        request.name(),
                        request.sort(),
                        prefix,
                        criticality,
                        kind,
                        actor.userId(),
                        OffsetDateTime.now(clock),
                        id,
                        request.version());
        if (changed != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        editor(actor);
        policyReference(actor, before, kind, newKind);
        var after = check(actor, id);
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.class.update",
                                "asset",
                                "ASSET_CLASS",
                                id,
                                actor.userId(),
                                actor.getUsername(),
                                "维护分类名称排序与子类本地策略",
                                Map.of("before", before, "after", after)))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        policyReference(actor, before, kind, newKind);
        var result = check(actor, id);
        if (request.policyProvided()
                && (!Objects.equals(prefix, result.tagPrefix())
                        || !Objects.equals(criticality, result.forceCriticality())
                        || !Objects.equals(kind, result.defaultSeKind())
                        || result.version() != before.version() + 1
                        || !request.name().equals(result.name())
                        || result.sort() != request.sort()
                        || result.enabled() != before.enabled()
                        || result.level() != before.level()
                        || !Objects.equals(before.parentId(), result.parentId())
                        || !Objects.equals(before.path(), result.path())
                        || !Objects.equals(before.code(), result.code())
                        || !Objects.equals(before.domainCode(), result.domainCode())
                        || !Objects.equals(before.specialtyCode(), result.specialtyCode())))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return result;
    }

    private void policyReference(
            UserPrincipal actor, ClassificationRef row, String kind, boolean newKind) {
        check(actor, row.id());
        if (newKind) {
            ClassificationAvailability.requireEnabled(jdbc, row.id(), true);
            catalogs.requireSpecialEquipmentKind(row, kind);
            check(actor, row.id());
        }
    }

    private ClassificationRef check(UserPrincipal actor, UUID id) {
        editor(actor);
        if (id == null) throw new BizException(CommonErrors.NOT_FOUND);
        var row = classes.get(id);
        if (row == null || !id.equals(row.id())) throw new BizException(CommonErrors.ACCESS_DENIED);
        editor(actor);
        var scope = scopes.scopeOf(actor.userId(), "ASSET_CLASS", true);
        editor(actor);
        if (scope == null
                || !actor.userId().equals(scope.userId())
                || !"ASSET_CLASS".equals(scope.docType()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        var owned =
                new DocumentScope(
                        Set.of(), row.specialtyCode(), row.domainCode(), false, true, true);
        if (!scope.grants().stream().anyMatch(g -> g.includesDocument(owned)))
            throw new BizException(CommonErrors.NOT_FOUND);
        editor(actor);
        return row;
    }

    @Transactional
    public ClassificationRef status(UUID id, Integer version, boolean enabled, String reason) {
        var actor = actor();
        check(actor, id);
        ClassificationAvailability.lock(jdbc, classes, id);
        var before = check(actor, id);
        if (version == null
                || version < 0
                || reason == null
                || reason.isBlank()
                || reason.length() > MAX_REASON_LENGTH)
            throw new BizException(CommonErrors.BAD_REQUEST);
        if (before.version() != version) throw new BizException(CommonErrors.VERSION_CONFLICT);
        if (before.enabled() == enabled)
            throw new BizException(
                    com.plant.eam.asset.domain.AssetErrors.CLASSIFICATION_ACTION_INVALID);
        if (enabled) ClassificationAvailability.requireEnabled(jdbc, id, false);
        if (enabled) catalogs.requireEnabled(before);
        check(actor, id);
        int changed =
                jdbc.update(
                        "update asset.equip_class set enabled=?,version=version+1,updated_by=?,updated_at=? where id=? and version=?",
                        enabled,
                        actor.userId(),
                        OffsetDateTime.now(clock),
                        id,
                        version);
        if (changed != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        editor(actor);
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                enabled ? "asset.class.enable" : "asset.class.disable",
                                "asset",
                                "ASSET_CLASS",
                                id,
                                actor.userId(),
                                actor.getUsername(),
                                "维护分类启停",
                                Map.of(
                                        "before",
                                        before.enabled(),
                                        "after",
                                        enabled,
                                        "reason",
                                        reason)))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        if (enabled) ClassificationAvailability.requireEnabled(jdbc, id, true);
        if (enabled) catalogs.requireEnabled(check(actor, id));
        return check(actor, id);
    }

    private void editor(UserPrincipal actor) {
        same(actor);
        if (!permissions.has(actor.userId(), "asset:class:view")
                || !permissions.has(actor.userId(), "asset:class:edit"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        same(actor);
    }

    private void same(UserPrincipal actor) {
        if (!actor.userId().equals(actor().userId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private UserPrincipal actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p;
    }
}

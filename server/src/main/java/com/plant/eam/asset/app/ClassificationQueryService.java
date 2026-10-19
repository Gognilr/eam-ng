package com.plant.eam.asset.app;

import com.plant.eam.asset.api.ClassificationApi;
import com.plant.eam.asset.api.ClassificationRef;
import com.plant.eam.attr.api.AttrTemplateApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.DocumentScope;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.lifecycle.api.ActionInfo;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "Q-440：JDBC绑定关联域/专业范围，按编号及读后实时复核，不提供内部全表旁路")
public class ClassificationQueryService implements ClassificationApi {
    private final JdbcTemplate jdbc;
    private final ClassificationCatalogAvailability catalogs;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final AttrTemplateApi templates;
    // hardcode-ok: 主数据标准第5节固定三级子类骨架，模板只绑定子类。
    private static final int LEAF_CLASS_LEVEL = 3;

    public ClassificationQueryService(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            UserScopeApi scopes,
            AttrTemplateApi templates,
            ClassificationCatalogAvailability catalogs) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.scopes = scopes;
        this.templates = templates;
        this.catalogs = java.util.Objects.requireNonNull(catalogs);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ClassificationRef> tree(UUID parentId) {
        UUID actor = actor();
        permission(actor);
        ScopeFilter scope = scope(actor);
        if (parentId != null) get(parentId);
        List<ClassificationRef> rows =
                jdbc.query(
                        """
                select c.* from asset.equip_class c
                where c.parent_id is not distinct from cast(? as uuid)
                  and exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
                    as g(all_organizations boolean,all_specialties boolean,specialty_codes jsonb,
                         all_domains boolean,domain_codes jsonb)
                    where g.all_organizations
                      and (g.all_specialties or jsonb_exists(g.specialty_codes,c.specialty_code))
                      and (g.all_domains or jsonb_exists(g.domain_codes,c.domain_code)))
                order by c.sort,c.code,c.id
                """,
                        this::row,
                        parentId,
                        scope.scopeGrantsJson());
        permission(actor);
        ScopeFilter current = scope(actor);
        if (parentId != null) get(parentId);
        return rows.stream().filter(row -> includes(current, row)).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ClassificationRef get(UUID id) {
        UUID actor = actor();
        permission(actor);
        ScopeFilter scope = scope(actor);
        List<ClassificationRef> rows =
                jdbc.query(
                        """
                select c.* from asset.equip_class c where c.id=?
                  and exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
                    as g(all_organizations boolean,all_specialties boolean,specialty_codes jsonb,
                         all_domains boolean,domain_codes jsonb)
                    where g.all_organizations
                      and (g.all_specialties or jsonb_exists(g.specialty_codes,c.specialty_code))
                      and (g.all_domains or jsonb_exists(g.domain_codes,c.domain_code)))
                """,
                        this::row,
                        id,
                        scope.scopeGrantsJson());
        if (rows.isEmpty()) throw new BizException(CommonErrors.NOT_FOUND);
        permission(actor);
        if (!includes(scope(actor), rows.getFirst()))
            throw new BizException(CommonErrors.NOT_FOUND);
        var row = rows.getFirst();
        var actions = actions(actor, row);
        permission(actor);
        if (!includes(scope(actor), row)) throw new BizException(CommonErrors.NOT_FOUND);
        return row.withActions(actions);
    }

    private List<ActionInfo> actions(UUID actor, ClassificationRef row) {
        if (!permissions.has(actor, "asset:class:edit")) return List.of();
        if (!includes(writeScope(actor), row)) return List.of();
        boolean bind =
                row.level() == LEAF_CLASS_LEVEL
                        && row.enabled()
                        && catalogs.available(row)
                        && ClassificationAvailability.enabled(jdbc, row.id(), true)
                        && permissions.has(actor, "sys:attr:view")
                        && !templates.hasExactBinding("EQUIP_CLASS", row.id().toString());
        permission(actor);
        if (!includes(writeScope(actor), row) || !permissions.has(actor, "asset:class:edit"))
            return List.of();
        var result = new java.util.ArrayList<ActionInfo>();
        result.add(
                new ActionInfo(
                        "edit",
                        "维护分类",
                        row.level() == LEAF_CLASS_LEVEL ? "名称排序与本地策略" : "名称与排序",
                        false));
        if (row.enabled()) result.add(new ActionInfo("disable", "停用分类", "停用分类", true));
        else if (ClassificationAvailability.enabled(jdbc, row.id(), false)
                && catalogs.available(row))
            result.add(new ActionInfo("enable", "启用分类", "启用分类", true));
        if (bind && permissions.has(actor, "sys:attr:view"))
            result.add(new ActionInfo("bind-template", "绑定独立模板", "绑定独立模板", true));
        permission(actor);
        return List.copyOf(result);
    }

    private ScopeFilter writeScope(UUID actor) {
        var result = scopes.scopeOf(actor, "ASSET_CLASS", true);
        if (result == null
                || !actor.equals(result.userId())
                || !"ASSET_CLASS".equals(result.docType()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        permission(actor);
        return result;
    }

    private ClassificationRef row(ResultSet rs, int index) throws SQLException {
        return new ClassificationRef(
                rs.getObject("id", UUID.class),
                rs.getObject("parent_id", UUID.class),
                rs.getString("path"),
                rs.getInt("level"),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("domain_code"),
                rs.getString("specialty_code"),
                rs.getString("tag_prefix"),
                rs.getString("force_criticality"),
                rs.getString("default_se_kind"),
                rs.getInt("sort"),
                rs.getBoolean("enabled"),
                rs.getInt("version"),
                List.of());
    }

    private boolean includes(ScopeFilter filter, ClassificationRef row) {
        DocumentScope ownership =
                new DocumentScope(
                        Set.of(), row.specialtyCode(), row.domainCode(), false, true, true);
        return filter.grants().stream().anyMatch(grant -> grant.includesDocument(ownership));
    }

    private ScopeFilter scope(UUID actor) {
        ScopeFilter result = scopes.scopeOf(actor, "ASSET_CLASS", false);
        if (result == null
                || !actor.equals(result.userId())
                || !"ASSET_CLASS".equals(result.docType()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        // Q-453：提供方返回的原范围对象不能代替返回后的可信身份及查看权限。
        permission(actor);
        return result;
    }

    private void permission(UUID actor) {
        if (!actor.equals(actor()) || !permissions.has(actor, "asset:class:view"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        if (!actor.equals(actor())) throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p.userId();
    }
}

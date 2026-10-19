package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.lifecycle.api.ActionInfo;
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
@NoDataScope(reason = "Q-465：型号JDBC读取绑定ASSET_CLASS同一域/专业grant，所属分类及可信身份权限在读取前后实时复核")
public class ModelQueryService implements ModelApi {
    // hardcode-ok: 04接口标准分页协议容量。
    private static final int SIZE_LIMIT = 500;
    // hardcode-ok: 主数据标准第5节固定三层分类，型号归属叶分类。
    private static final int LEAF_LEVEL = 3;
    private final JdbcTemplate jdbc;
    private final ClassificationApi classes;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final ObjectMapper mapper;
    private final ClassificationCatalogAvailability catalogs;

    public ModelQueryService(
            JdbcTemplate jdbc,
            ClassificationApi classes,
            PermissionApi permissions,
            UserScopeApi scopes,
            ObjectMapper mapper,
            ClassificationCatalogAvailability catalogs) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.classes = Objects.requireNonNull(classes);
        this.permissions = Objects.requireNonNull(permissions);
        this.scopes = Objects.requireNonNull(scopes);
        this.mapper = Objects.requireNonNull(mapper);
        this.catalogs = Objects.requireNonNull(catalogs);
    }

    @Override
    @Transactional(readOnly = true)
    public ModelView get(UUID id) {
        var actor = actor();
        check(actor);
        if (id == null) throw missing();
        var scope = scope(actor);
        var rows =
                jdbc.query(
                        """
            select m.* from asset.model m join asset.equip_class c on c.id=m.class_id where m.id=?
            and exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
              as g(all_organizations boolean,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
              where g.all_organizations
                and (g.all_specialties or jsonb_exists(g.specialty_codes,c.specialty_code))
                and (g.all_domains or jsonb_exists(g.domain_codes,c.domain_code)))
            """,
                        this::row,
                        id,
                        scope.scopeGrantsJson());
        check(actor);
        if (rows.isEmpty()) throw missing();
        var row = rows.getFirst();
        if (!id.equals(row.id())) throw denied();
        parent(actor, row.classId());
        check(actor);
        var result = actions(actor, row);
        parent(actor, row.classId());
        check(actor);
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<ModelView> list(UUID classId, int page, int size) {
        var actor = actor();
        check(actor);
        if (page < 1 || size < 1 || size > SIZE_LIMIT)
            throw new BizException(CommonErrors.BAD_REQUEST);
        var scope = parent(actor, classId);
        Long total =
                jdbc.queryForObject(
                        """
            select count(*) from asset.model m join asset.equip_class c on c.id=m.class_id where m.class_id=?
            and exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
              as g(all_organizations boolean,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
              where g.all_organizations
                and (g.all_specialties or jsonb_exists(g.specialty_codes,c.specialty_code))
                and (g.all_domains or jsonb_exists(g.domain_codes,c.domain_code)))
            """,
                        Long.class,
                        classId,
                        scope.scopeGrantsJson());
        scope = parent(actor, classId);
        var rows =
                jdbc.query(
                        """
            select m.* from asset.model m join asset.equip_class c on c.id=m.class_id where m.class_id=?
            and exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
              as g(all_organizations boolean,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
              where g.all_organizations
                and (g.all_specialties or jsonb_exists(g.specialty_codes,c.specialty_code))
                and (g.all_domains or jsonb_exists(g.domain_codes,c.domain_code)))
            order by m.model_no,m.id limit ? offset ?
            """,
                        this::row,
                        classId,
                        scope.scopeGrantsJson(),
                        size,
                        ((long) page - 1) * size);
        if (rows.stream().anyMatch(row -> !classId.equals(row.classId()))) throw denied();
        rows = rows.stream().map(row -> actions(actor, row)).toList();
        parent(actor, classId);
        check(actor);
        return new PageResult<>(rows, Objects.requireNonNull(total), page, size);
    }

    private ScopeFilter parent(UserPrincipal actor, UUID id) {
        check(actor);
        if (id == null) throw missing();
        var parent = classes.get(id);
        check(actor);
        if (parent == null || !id.equals(parent.id())) throw denied();
        var scope = scope(actor);
        var ownership =
                new DocumentScope(
                        Set.of(), parent.specialtyCode(), parent.domainCode(), false, true, true);
        if (!scope.grants().stream().anyMatch(grant -> grant.includesDocument(ownership)))
            throw missing();
        check(actor);
        return scope;
    }

    private ScopeFilter scope(UserPrincipal actor) {
        return scope(actor, false);
    }

    private ScopeFilter scope(UserPrincipal actor, boolean write) {
        check(actor);
        var scope = scopes.scopeOf(actor.userId(), "ASSET_CLASS", write);
        check(actor);
        if (scope == null
                || !actor.userId().equals(scope.userId())
                || !"ASSET_CLASS".equals(scope.docType())) throw denied();
        return scope;
    }

    private ModelView actions(UserPrincipal actor, ModelView row) {
        var parent = classes.get(row.classId());
        check(actor);
        if (parent == null || !row.classId().equals(parent.id())) throw denied();
        var owned =
                new DocumentScope(
                        Set.of(), parent.specialtyCode(), parent.domainCode(), false, true, true);
        var result = new ArrayList<ActionInfo>();
        if (parent.level() == LEAF_LEVEL && includes(scope(actor, true), owned)) {
            if (row.enabled()) result.add(new ActionInfo("disable", "停用型号", "停用型号", true));
            else if (ClassificationAvailability.enabled(jdbc, parent.id(), true)
                    && catalogs.available(parent)
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "select enabled from asset.manufacturer where id=?",
                                    Boolean.class,
                                    row.manufacturerId())))
                result.add(new ActionInfo("enable", "启用型号", "启用型号", true));
            result.add(new ActionInfo("edit", "维护型号", "修改参数与备注，保留身份与历史", false));
        }
        check(actor);
        if (!includes(scope(actor, true), owned)) result.clear();
        return new ModelView(
                row.id(),
                row.manufacturerId(),
                row.modelNo(),
                row.classId(),
                row.commonAttrs(),
                row.attrVersionId(),
                row.remark(),
                row.enabled(),
                row.version(),
                row.createdAt(),
                row.createdBy(),
                row.updatedAt(),
                row.updatedBy(),
                result);
    }

    private boolean includes(ScopeFilter scope, DocumentScope owned) {
        return scope.grants().stream().anyMatch(grant -> grant.includesDocument(owned));
    }

    private ModelView row(ResultSet rs, int index) throws SQLException {
        String json = rs.getString("common_attrs");
        return new ModelView(
                rs.getObject("id", UUID.class),
                rs.getObject("manufacturer_id", UUID.class),
                rs.getString("model_no"),
                rs.getObject("class_id", UUID.class),
                json == null ? null : mapper.readTree(json),
                rs.getObject("attr_version_id", UUID.class),
                rs.getString("remark"),
                rs.getBoolean("enabled"),
                rs.getInt("version"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("created_by", UUID.class),
                rs.getObject("updated_at", OffsetDateTime.class),
                rs.getObject("updated_by", UUID.class),
                List.of());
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
        if (!actor.userId().equals(actor().userId())) throw denied();
        if (!permissions.has(actor.userId(), "asset:model:edit")
                || !permissions.has(actor.userId(), "asset:class:view")) throw denied();
        if (!actor.userId().equals(actor().userId())) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }
}

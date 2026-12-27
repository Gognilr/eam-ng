package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@NoDataScope(reason = "分类查看并绑定 EQUIPMENT 同一授权的属地、专业、域 WRITE，逐项复用台账 READ 和对象 WRITE")
class EquipmentSelectionService implements EquipmentSelectionApi {
    private final JdbcTemplate db;
    private final EquipmentApi equipment;
    private final ClassificationApi classes;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final DataScopeChecker access;

    EquipmentSelectionService(
            JdbcTemplate db,
            EquipmentApi equipment,
            ClassificationApi classes,
            PermissionApi permissions,
            UserScopeApi scopes,
            DataScopeChecker access) {
        this.db = db;
        this.equipment = equipment;
        this.classes = classes;
        this.permissions = permissions;
        this.scopes = scopes;
        this.access = access;
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || !permissions.has(p.userId(), "asset:equipment:view"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return p.userId();
    }

    @Transactional(readOnly = true)
    public List<EquipmentRef> writableInClass(UUID classId) {
        var user = actor();
        classes.get(classId);
        var scope = scopes.scopeOf(user, "EQUIPMENT", true);
        if (!user.equals(scope.userId()) || !"EQUIPMENT".equals(scope.docType()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        var ids =
                db.queryForList(
                        """
                        select e.id from asset.equipment e where e.class_id=?
                        and exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
                            as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                            where (g.all_organizations or jsonb_exists(g.org_ids,cast(e.owner_org_id as text)))
                              and (g.all_specialties or jsonb_exists(g.specialty_codes,e.specialty_code))
                              and (g.all_domains or jsonb_exists(g.domain_codes,e.domain_code)))
                        order by e.id
                        """,
                        UUID.class,
                        classId,
                        scope.scopeGrantsJson());
        var result = new ArrayList<EquipmentRef>();
        for (var id : ids) {
            var e = equipment.get(id);
            access.requireWrite("EQUIPMENT", id);
            if (!classId.equals(e.classId())) throw new BizException(CommonErrors.VERSION_CONFLICT);
            result.add(e);
        }
        if (!user.equals(actor())
                || !new HashSet<>(scope.grants())
                        .equals(new HashSet<>(scopes.scopeOf(user, "EQUIPMENT", true).grants())))
            throw new BizException(CommonErrors.NOT_FOUND);
        return List.copyOf(result);
    }
}

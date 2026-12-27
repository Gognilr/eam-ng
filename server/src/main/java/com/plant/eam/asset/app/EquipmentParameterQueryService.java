package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.attr.api.EquipmentParameterApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** B01 W03 / Q-508、Q-682：只按已授权的实物行解释参数，不暴露模板查询。 */
@Service
@NoDataScope(reason = "绑定父设备 id、版本及归属，自有原值前后经 EquipmentApi 和同一三维 READ 复核")
public class EquipmentParameterQueryService {
    private final JdbcTemplate jdbc;
    private final EquipmentApi equipment;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> owners;
    private final EquipmentParameterApi parameters;
    private final EquipmentParameterReferences references;

    public EquipmentParameterQueryService(
            JdbcTemplate jdbc,
            EquipmentApi equipment,
            UserScopeApi scopes,
            List<DocScopeApi> owners,
            EquipmentParameterApi parameters,
            EquipmentParameterReferences references) {
        this.jdbc = jdbc;
        this.equipment = equipment;
        this.scopes = scopes;
        this.owners = List.copyOf(owners);
        this.parameters = parameters;
        this.references = references;
    }

    @Transactional(readOnly = true)
    public EquipmentParameterView get(UUID id) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || user.userId() == null)
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        var before = source(auth, user.userId(), id);
        var data = before.data();
        var fields = parameters.read(before.parent().classId(), data.versionId(), data.json());
        same(auth);
        var rows = references.resolve(auth, user.userId(), id, fields.orElseGet(List::of));
        // 即使是空表，也不能在模板改绑、父行变化、切换登录或撤权后返回旧结果。
        if (!fields.equals(
                parameters.read(before.parent().classId(), data.versionId(), data.json())))
            throw missing();
        same(auth);
        if (!rows.equals(references.resolve(auth, user.userId(), id, fields.orElseGet(List::of)))
                || !before.equals(source(auth, user.userId(), id))) throw missing();
        return new EquipmentParameterView(
                id, before.parent().version(), fields.isPresent() ? data.versionId() : null, rows);
    }

    private record Values(UUID versionId, String json) {}

    private record Source(
            EquipmentRef parent, List<ScopeGrant> grants, Set<UUID> participants, Values data) {}

    private Source source(Authentication auth, UUID actor, UUID id) {
        same(auth);
        if (id == null) throw missing();
        if (owners.stream().filter(o -> "EQUIPMENT".equals(o.docType())).count() != 1)
            throw denied();
        var scope = scopes.scopeOf(actor, "EQUIPMENT", false);
        if (scope == null || !actor.equals(scope.userId()) || !"EQUIPMENT".equals(scope.docType()))
            throw denied();
        same(auth);
        var parent = equipment.get(id);
        if (parent == null || !id.equals(parent.id())) throw denied();
        same(auth);
        // 直接使用 jsonb 文本，避免通用 JSON 树先转为 double 而丢失原精度。
        var rows =
                jdbc.query(
                        """
                select attr_version_id,attrs::text from asset.equipment
                where id=? and version=? and class_id=? and owner_org_id is not distinct from ?
                    and specialty_code=? and domain_code=?
                """,
                        (rs, n) -> new Values(rs.getObject(1, UUID.class), rs.getString(2)),
                        id,
                        parent.version(),
                        parent.classId(),
                        parent.ownerOrgId(),
                        parent.specialtyCode(),
                        parent.domainCode());
        same(auth);
        if (rows.size() != 1 || !parent.equals(equipment.get(id))) throw missing();
        same(auth);
        return new Source(parent, scope.grants(), scope.participantDocIds(), rows.getFirst());
    }

    static void same(Authentication auth) {
        if (auth != SecurityContextHolder.getContext().getAuthentication()
                || !auth.isAuthenticated()) throw denied();
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private static BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }
}

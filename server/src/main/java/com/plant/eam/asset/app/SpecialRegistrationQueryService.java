package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-561：固定绑定设备id，可信主体/equipment编辑权限/唯一设备拥有方/实时READ及完整父和登记首尾复核")
public class SpecialRegistrationQueryService implements SpecialRegistrationApi {
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> owners;
    private final ObjectMapper mapper;

    public SpecialRegistrationQueryService(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            UserScopeApi scopes,
            List<DocScopeApi> owners,
            ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.scopes = scopes;
        this.owners = List.copyOf(owners);
        this.mapper = mapper;
    }

    @Override
    @Transactional(readOnly = true)
    public SpecialRegistrationRef get(UUID equipmentId) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        identity(auth);
        var parent = require(auth, equipmentId);
        var before = registration(equipmentId);
        if (!parent.equals(require(auth, equipmentId)) || !before.equals(registration(equipmentId)))
            throw missing();
        if (!parent.equals(require(auth, equipmentId))) throw missing();
        return before;
    }

    private JsonNode require(Authentication expected, UUID id) {
        UUID actor = identity(expected);
        permission(actor);
        if (id == null) throw missing();
        var ownership =
                owners.stream().filter(owner -> "EQUIPMENT".equals(owner.docType())).toList();
        if (ownership.size() != 1) throw denied();
        var before = scopes.scopeOf(actor, "EQUIPMENT", false);
        var document = ownership.getFirst().scopeOf(id).orElseThrow(this::missing);
        var after = scopes.scopeOf(actor, "EQUIPMENT", false);
        for (var scope : Arrays.asList(before, after)) {
            if (scope == null
                    || !actor.equals(scope.userId())
                    || !"EQUIPMENT".equals(scope.docType())) throw denied();
            if (!scope.includesDocument(id, document, false)) throw missing();
        }
        var parent =
                jdbc.query(
                        "select to_jsonb(e) from asset.equipment e where id=?",
                        (rs, n) -> mapper.readTree(rs.getString(1)),
                        id);
        if (parent.size() != 1) throw missing();
        permission(actor);
        identity(expected);
        return parent.getFirst();
    }

    private SpecialRegistrationRef registration(UUID id) {
        var result =
                jdbc.query(
                        "select * from asset.special_equipment_reg where equipment_id=?",
                        (rs, n) ->
                                new SpecialRegistrationRef(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("equipment_id", UUID.class),
                                        rs.getString("reg_cert_no"),
                                        rs.getString("register_code"),
                                        rs.getString("device_code"),
                                        rs.getString("internal_no"),
                                        rs.getString("inspection_org"),
                                        rs.getObject(
                                                "last_inspection_date", java.time.LocalDate.class),
                                        rs.getString("inspection_conclusion"),
                                        rs.getObject("inspection_cycle_months", Integer.class),
                                        rs.getObject(
                                                "next_inspection_date", java.time.LocalDate.class),
                                        rs.getBoolean("next_date_manual"),
                                        rs.getString("safety_grade"),
                                        rs.getString("attrs") == null
                                                ? null
                                                : mapper.readTree(rs.getString("attrs")),
                                        rs.getObject("attr_version_id", UUID.class),
                                        rs.getInt("version")),
                        id);
        if (result.size() != 1) throw missing();
        return result.getFirst();
    }

    private UUID identity(Authentication expected) {
        if (expected == null
                || SecurityContextHolder.getContext().getAuthentication() != expected
                || !expected.isAuthenticated()
                || !(expected.getPrincipal() instanceof UserPrincipal user)) throw denied();
        return user.userId();
    }

    private void permission(UUID actor) {
        if (!permissions.has(actor, "asset:equipment:edit")) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }
}

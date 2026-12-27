package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-554：固定绑定设备id，可信主体/criticality权限/唯一Equipment拥有方/实时READ及完整父和分页结果首尾复核")
public class CriticalityHistoryQueryService implements CriticalityAssessmentApi {
    // hardcode-ok: 04第4节分页协议上限，非业务策略。
    private static final int PAGE_LIMIT = 200;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> owners;
    private final ObjectMapper mapper;

    public CriticalityHistoryQueryService(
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
    public PageResult<CriticalityAssessmentRef> history(UUID equipmentId, int page, int size) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        identity(auth);
        if (page < 1 || size < 1 || size > PAGE_LIMIT)
            throw new BizException(CommonErrors.BAD_REQUEST);
        var before = require(auth, equipmentId);
        long count = count(equipmentId);
        var rows = rows(equipmentId, page, size);
        if (!before.equals(require(auth, equipmentId))
                || count != count(equipmentId)
                || !rows.equals(rows(equipmentId, page, size))) throw missing();
        if (!before.equals(require(auth, equipmentId))) throw missing();
        return new PageResult<>(rows, count, page, size);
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

    private long count(UUID id) {
        return jdbc.queryForObject(
                "select count(*) from asset.criticality_assessment where equipment_id=?",
                Long.class,
                id);
    }

    private List<CriticalityAssessmentRef> rows(UUID id, int page, int size) {
        return jdbc.query(
                "select * from asset.criticality_assessment where equipment_id=? order by assessed_at desc,id desc limit ? offset ?",
                (rs, n) ->
                        new CriticalityAssessmentRef(
                                rs.getObject("id", UUID.class),
                                rs.getObject("equipment_id", UUID.class),
                                rs.getInt("s_score"),
                                rs.getInt("e_score"),
                                rs.getInt("p_score"),
                                rs.getInt("m_score"),
                                rs.getInt("f_score"),
                                rs.getBigDecimal("weighted_score"),
                                rs.getString("result_level"),
                                rs.getString("basis"),
                                mapper.reader()
                                        .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                                        .readTree(rs.getString("model_snapshot")),
                                rs.getObject("assessor_id", UUID.class),
                                rs.getObject("assessed_at", OffsetDateTime.class),
                                rs.getString("remark"),
                                rs.getInt("version")),
                id,
                size,
                (long) (page - 1) * size);
    }

    private UUID identity(Authentication expected) {
        if (expected == null
                || SecurityContextHolder.getContext().getAuthentication() != expected
                || !expected.isAuthenticated()
                || !(expected.getPrincipal() instanceof UserPrincipal user)) throw denied();
        return user.userId();
    }

    private void permission(UUID actor) {
        if (!permissions.has(actor, "asset:criticality:edit")) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }
}

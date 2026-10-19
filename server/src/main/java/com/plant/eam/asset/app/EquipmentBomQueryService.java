package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.sql.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-557：固定绑定设备/型号id，只读自有BOM；bom权限/唯一父归属方/实时READ及完整父、计数、分页首尾复核")
public class EquipmentBomQueryService implements EquipmentBomApi {
    // hardcode-ok: 04分页协议上限，非业务策略。
    private static final int PAGE_LIMIT = 200;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> owners;
    private final ObjectMapper mapper;

    public EquipmentBomQueryService(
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
    public PageResult<BomRef> equipment(UUID id, int page, int size) {
        return read(id, false, page, size);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<BomRef> model(UUID id, int page, int size) {
        return read(id, true, page, size);
    }

    private PageResult<BomRef> read(UUID id, boolean model, int page, int size) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        identity(auth);
        if (page < 1 || size < 1 || size > PAGE_LIMIT)
            throw new BizException(CommonErrors.BAD_REQUEST);
        var original = require(auth, id, model);
        long total = count(id, model);
        var rows = rows(id, model, page, size);
        if (!original.equals(require(auth, id, model))
                || total != count(id, model)
                || !rows.equals(rows(id, model, page, size))) throw missing();
        if (!original.equals(require(auth, id, model))) throw missing();
        return new PageResult<>(rows, total, page, size);
    }

    private record Parent(JsonNode data, DocumentScope ownership) {}

    private Parent require(Authentication expected, UUID id, boolean model) {
        UUID actor = identity(expected);
        permission(actor);
        if (id == null) throw missing();
        var parents =
                jdbc.query(
                        model
                                ? "select to_jsonb(m) from asset.model m where id=?"
                                : "select to_jsonb(e) from asset.equipment e where id=?",
                        (rs, n) -> mapper.readTree(rs.getString(1)),
                        id);
        if (parents.size() != 1) throw missing();
        var data = parents.getFirst();
        String type = model ? "ASSET_CLASS" : "EQUIPMENT";
        UUID scopeId = model ? UUID.fromString(data.get("class_id").asText()) : id;
        var matching = owners.stream().filter(owner -> type.equals(owner.docType())).toList();
        if (matching.size() != 1) throw denied();
        var before = scopes.scopeOf(actor, type, false);
        var document = matching.getFirst().scopeOf(scopeId).orElseThrow(this::missing);
        var after = scopes.scopeOf(actor, type, false);
        for (var scope : Arrays.asList(before, after)) {
            if (scope == null || !actor.equals(scope.userId()) || !type.equals(scope.docType()))
                throw denied();
            if (!scope.includesDocument(scopeId, document, false)) throw missing();
        }
        permission(actor);
        identity(expected);
        return new Parent(data, document);
    }

    private long count(UUID id, boolean model) {
        return jdbc.queryForObject(
                model
                        ? "select count(*) from asset.equipment_bom where model_id=? and deleted_at is null"
                        : "select count(*) from asset.equipment_bom where equipment_id=? and deleted_at is null",
                Long.class,
                id);
    }

    private List<BomRef> rows(UUID id, boolean model, int page, int size) {
        return jdbc.query(
                model
                        ? "select * from asset.equipment_bom where model_id=? and deleted_at is null order by sort,id limit ? offset ?"
                        : "select * from asset.equipment_bom where equipment_id=? and deleted_at is null order by sort,id limit ? offset ?",
                (rs, n) -> row(rs),
                id,
                size,
                (long) (page - 1) * size);
    }

    private BomRef row(ResultSet rs) throws SQLException {
        return new BomRef(
                rs.getObject("id", UUID.class),
                rs.getObject("equipment_id", UUID.class),
                rs.getObject("model_id", UUID.class),
                rs.getString("part_code"),
                rs.getString("part_name"),
                rs.getString("u8_inv_code"),
                rs.getBigDecimal("qty"),
                rs.getString("unit"),
                rs.getBoolean("key_spare"),
                rs.getBigDecimal("min_stock_qty"),
                rs.getInt("sort"),
                rs.getString("remark"),
                rs.getInt("version"));
    }

    private UUID identity(Authentication expected) {
        if (expected == null
                || SecurityContextHolder.getContext().getAuthentication() != expected
                || !expected.isAuthenticated()
                || !(expected.getPrincipal() instanceof UserPrincipal user)) throw denied();
        return user.userId();
    }

    private void permission(UUID actor) {
        if (!permissions.has(actor, "asset:bom:edit")) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }
}

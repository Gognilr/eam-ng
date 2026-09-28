package com.plant.eam.authz.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.domain.AuthzErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.ScopeGrant;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.org.api.OrgQueryApi;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RoleManagementService {

    private final JdbcTemplate jdbcTemplate;
    private final Ids ids;
    private final Clock clock;
    private final CurrentUserApi currentUserApi;
    private final UserQueryApi userQueryApi;
    private final OrgQueryApi orgQueryApi;
    private final AuditApi auditApi;
    private final AuthorizationServices authorizationServices;

    public RoleManagementService(
            JdbcTemplate jdbcTemplate,
            Ids ids,
            Clock clock,
            CurrentUserApi currentUserApi,
            UserQueryApi userQueryApi,
            OrgQueryApi orgQueryApi,
            AuditApi auditApi,
            AuthorizationServices authorizationServices) {
        this.jdbcTemplate = jdbcTemplate;
        this.ids = ids;
        this.clock = clock;
        this.currentUserApi = currentUserApi;
        this.userQueryApi = userQueryApi;
        this.orgQueryApi = orgQueryApi;
        this.auditApi = auditApi;
        this.authorizationServices = authorizationServices;
    }

    @Transactional(readOnly = true)
    public List<RoleView> roles() {
        return jdbcTemplate.query(
                "select id, code, name, builtin, description, enabled, version from sys.auth_role order by builtin desc, code",
                this::roleView);
    }

    @Transactional(readOnly = true)
    public RoleView role(UUID id) {
        return findRole(id);
    }

    @Transactional(readOnly = true)
    public List<PermissionNode> permissionTree() {
        List<PermissionRow> rows =
                jdbcTemplate.query(
                        "select code, module_code, name, perm_type, parent_code, sort from sys.auth_permission where deprecated = false order by module_code, sort, code",
                        (rs, rowNum) ->
                                new PermissionRow(
                                        rs.getString("code"),
                                        rs.getString("module_code"),
                                        rs.getString("name"),
                                        rs.getString("perm_type"),
                                        rs.getString("parent_code"),
                                        rs.getInt("sort")));
        Map<String, PermissionBuilder> builders =
                rows.stream()
                        .collect(
                                Collectors.toMap(
                                        PermissionRow::code,
                                        PermissionBuilder::new,
                                        (first, ignored) -> first,
                                        LinkedHashMap::new));
        List<PermissionBuilder> roots = new ArrayList<>();
        for (PermissionBuilder builder : builders.values()) {
            PermissionBuilder parent = builders.get(builder.row.parentCode());
            if (parent == null || parent == builder) {
                roots.add(builder);
            } else {
                parent.children.add(builder);
            }
        }
        return roots.stream()
                .sorted(PermissionBuilder.ORDER)
                .map(builder -> builder.toNode(Set.of()))
                .toList();
    }

    @Transactional
    public RoleView createRole(CreateRoleCommand command) {
        requireText(command.code(), 50);
        requireText(command.name(), 100);
        requireLength(command.description(), 300);
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        CurrentUser actor = currentUserApi.current();
        try {
            jdbcTemplate.update(
                    "insert into sys.auth_role (id, created_at, created_by, updated_at, updated_by, version, code, name, builtin, description, enabled) values (?, ?, ?, ?, ?, 0, ?, ?, false, ?, true)",
                    id,
                    now,
                    actor.id(),
                    now,
                    actor.id(),
                    command.code().strip(),
                    command.name().strip(),
                    trimToNull(command.description()));
        } catch (DuplicateKeyException exception) {
            throw new BizException(AuthzErrors.INVALID_ROLE_COMMAND);
        }
        audit("authz.role.create", "新增角色", id, Map.of("code", command.code().strip()), actor);
        authorizationServices.authorizationChanged();
        return findRole(id);
    }

    @Transactional
    public RoleView updateRole(UUID id, UpdateRoleCommand command) {
        requireText(command.name(), 100);
        requireLength(command.description(), 300);
        RoleView current = findRoleForUpdate(id);
        checkVersion(current.version(), command.version());
        CurrentUser actor = currentUserApi.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbcTemplate.update(
                        "update sys.auth_role set name = ?, description = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                        command.name().strip(),
                        trimToNull(command.description()),
                        now,
                        actor.id(),
                        id,
                        command.version());
        requireUpdated(updated);
        audit(
                "authz.role.update",
                "修改角色",
                id,
                Map.of(
                        "name",
                        command.name().strip(),
                        "description",
                        nullSafe(command.description())),
                actor);
        authorizationServices.authorizationChanged();
        return findRole(id);
    }

    @Transactional
    public void disableRole(UUID id, long version) {
        RoleView current = findRoleForUpdate(id);
        checkVersion(current.version(), version);
        if (current.builtin()) {
            throw new BizException(AuthzErrors.BUILTIN_ROLE_DELETE_DENIED);
        }
        if (!current.enabled()) {
            return;
        }
        CurrentUser actor = currentUserApi.current();
        int updated =
                jdbcTemplate.update(
                        "update sys.auth_role set enabled = false, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and builtin = false",
                        OffsetDateTime.now(clock),
                        actor.id(),
                        id,
                        version);
        requireUpdated(updated);
        audit("authz.role.disable", "停用角色", id, Map.of("code", current.code()), actor);
        authorizationServices.authorizationChanged();
    }

    @Transactional(readOnly = true)
    public List<String> rolePermissionCodes(UUID roleId) {
        requireRole(roleId);
        return jdbcTemplate.query(
                "select permission_code from sys.auth_role_permission where role_id = ? order by permission_code",
                (rs, rowNum) -> rs.getString(1),
                roleId);
    }

    @Transactional
    public List<String> replaceRolePermissions(UUID roleId, ReplacePermissionsCommand command) {
        RoleView role = findRoleForUpdate(roleId);
        checkVersion(role.version(), command.version());
        Set<String> codes = normalizedStrings(command.permissionCodes());
        if (!codes.isEmpty()) {
            Integer found =
                    jdbcTemplate.query(
                            connection -> {
                                PreparedStatement statement =
                                        connection.prepareStatement(
                                                "select count(*) from sys.auth_permission where code = any (?) and deprecated = false");
                                statement.setArray(
                                        1,
                                        connection.createArrayOf(
                                                "varchar", codes.toArray(String[]::new)));
                                return statement;
                            },
                            rs -> {
                                rs.next();
                                return rs.getInt(1);
                            });
            if (found == null || found != codes.size()) {
                throw new BizException(AuthzErrors.PERMISSION_NOT_FOUND);
            }
        }
        CurrentUser actor = currentUserApi.current();
        advanceRoleVersion(role, command.version(), actor);
        List<String> previous = rolePermissionCodes(roleId);
        jdbcTemplate.update("delete from sys.auth_role_permission where role_id = ?", roleId);
        for (String code : codes) {
            jdbcTemplate.update(
                    "insert into sys.auth_role_permission (role_id, permission_code) values (?, ?)",
                    roleId,
                    code);
        }
        audit(
                "authz.role.permissions.replace",
                "替换角色权限点",
                roleId,
                Map.of("before", previous, "after", codes.stream().sorted().toList()),
                actor);
        authorizationServices.authorizationChanged();
        return codes.stream().sorted().toList();
    }

    @Transactional(readOnly = true)
    public List<UUID> rolePostIds(UUID roleId) {
        requireRole(roleId);
        return jdbcTemplate.query(
                "select post_id from sys.auth_post_role where role_id = ? order by post_id",
                (rs, rowNum) -> rs.getObject(1, UUID.class),
                roleId);
    }

    @Transactional
    public List<UUID> replaceRolePosts(UUID roleId, ReplacePostsCommand command) {
        RoleView role = findRoleForUpdate(roleId);
        checkVersion(role.version(), command.version());
        Set<UUID> postIds = normalizedValues(command.postIds());
        if (postIds.stream().anyMatch(postId -> !orgQueryApi.activePost(postId))) {
            throw new BizException(AuthzErrors.INVALID_ROLE_COMMAND);
        }
        CurrentUser actor = currentUserApi.current();
        advanceRoleVersion(role, command.version(), actor);
        List<UUID> previous = rolePostIds(roleId);
        jdbcTemplate.update("delete from sys.auth_post_role where role_id = ?", roleId);
        for (UUID postId : postIds) {
            jdbcTemplate.update(
                    "insert into sys.auth_post_role (post_id, role_id) values (?, ?)",
                    postId,
                    roleId);
        }
        audit(
                "authz.role.posts.replace",
                "替换角色岗位",
                roleId,
                Map.of("before", previous, "after", postIds.stream().sorted().toList()),
                actor);
        authorizationServices.authorizationChanged();
        return postIds.stream().sorted().toList();
    }

    @Transactional(readOnly = true)
    public List<ScopeRuleView> scopeRules(UUID roleId) {
        requireRole(roleId);
        return jdbcTemplate.query(
                "select id, role_id, access, doc_types, org_scope, org_ids, specialty_scope, specialty_codes, domain_scope, domain_codes, remark, enabled, version from sys.auth_scope_rule where role_id = ? order by created_at, id",
                (rs, rowNum) ->
                        new ScopeRuleView(
                                rs.getObject("id", UUID.class),
                                rs.getObject("role_id", UUID.class),
                                rs.getString("access"),
                                stringArray(rs.getArray("doc_types")),
                                rs.getString("org_scope"),
                                uuidArray(rs.getArray("org_ids")),
                                rs.getString("specialty_scope"),
                                stringArray(rs.getArray("specialty_codes")),
                                rs.getString("domain_scope"),
                                stringArray(rs.getArray("domain_codes")),
                                rs.getString("remark"),
                                rs.getBoolean("enabled"),
                                rs.getLong("version")),
                roleId);
    }

    @Transactional
    public ScopeRuleView createScopeRule(UUID roleId, ScopeRuleCommand command) {
        validateScopeRule(command);
        requireRole(roleId);
        UUID id = ids.newId();
        CurrentUser actor = currentUserApi.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                connection -> {
                    PreparedStatement statement =
                            connection.prepareStatement(
                                    "insert into sys.auth_scope_rule (id, created_at, created_by, updated_at, updated_by, version, role_id, access, doc_types, org_scope, org_ids, specialty_scope, specialty_codes, domain_scope, domain_codes, remark, enabled) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, true)");
                    statement.setObject(1, id);
                    statement.setObject(2, now);
                    statement.setObject(3, actor.id());
                    statement.setObject(4, now);
                    statement.setObject(5, actor.id());
                    statement.setObject(6, roleId);
                    statement.setString(7, command.access());
                    setArray(connection, statement, 8, command.docTypes(), "varchar");
                    statement.setString(9, command.orgScope());
                    setArray(connection, statement, 10, command.orgIds(), "uuid");
                    statement.setString(11, command.specialtyScope());
                    setArray(connection, statement, 12, command.specialtyCodes(), "varchar");
                    statement.setString(13, command.domainScope());
                    setArray(connection, statement, 14, command.domainCodes(), "varchar");
                    statement.setString(15, trimToNull(command.remark()));
                    return statement;
                });
        audit(
                "authz.scope-rule.create",
                "新增数据范围规则",
                id,
                Map.of(
                        "roleId",
                        roleId,
                        "access",
                        command.access(),
                        "orgScope",
                        command.orgScope()),
                actor);
        authorizationServices.authorizationChanged();
        return scopeRules(roleId).stream()
                .filter(rule -> rule.id().equals(id))
                .findFirst()
                .orElseThrow();
    }

    @Transactional
    public ScopeRuleView updateScopeRule(UUID roleId, UUID ruleId, ScopeRuleCommand command) {
        validateScopeRule(command);
        ScopeRuleView current = findScopeRuleForUpdate(roleId, ruleId);
        checkVersion(current.version(), command.version());
        CurrentUser actor = currentUserApi.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbcTemplate.update(
                        connection -> {
                            PreparedStatement statement =
                                    connection.prepareStatement(
                                            "update sys.auth_scope_rule set access = ?, doc_types = ?, org_scope = ?, org_ids = ?, specialty_scope = ?, specialty_codes = ?, domain_scope = ?, domain_codes = ?, remark = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and role_id = ? and version = ?");
                            statement.setString(1, command.access());
                            setArray(connection, statement, 2, command.docTypes(), "varchar");
                            statement.setString(3, command.orgScope());
                            setArray(connection, statement, 4, command.orgIds(), "uuid");
                            statement.setString(5, command.specialtyScope());
                            setArray(connection, statement, 6, command.specialtyCodes(), "varchar");
                            statement.setString(7, command.domainScope());
                            setArray(connection, statement, 8, command.domainCodes(), "varchar");
                            statement.setString(9, trimToNull(command.remark()));
                            statement.setObject(10, now);
                            statement.setObject(11, actor.id());
                            statement.setObject(12, ruleId);
                            statement.setObject(13, roleId);
                            statement.setLong(14, command.version());
                            return statement;
                        });
        requireUpdated(updated);
        audit(
                "authz.scope-rule.update",
                "修改数据范围规则",
                ruleId,
                Map.of(
                        "before",
                        current,
                        "access",
                        command.access(),
                        "orgScope",
                        command.orgScope()),
                actor);
        authorizationServices.authorizationChanged();
        return findScopeRule(roleId, ruleId);
    }

    @Transactional
    public void disableScopeRule(UUID roleId, UUID ruleId, long version) {
        ScopeRuleView current = findScopeRuleForUpdate(roleId, ruleId);
        checkVersion(current.version(), version);
        if (!current.enabled()) {
            return;
        }
        CurrentUser actor = currentUserApi.current();
        int updated =
                jdbcTemplate.update(
                        "update sys.auth_scope_rule set enabled = false, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and role_id = ? and version = ?",
                        OffsetDateTime.now(clock),
                        actor.id(),
                        ruleId,
                        roleId,
                        version);
        requireUpdated(updated);
        audit("authz.scope-rule.disable", "停用数据范围规则", ruleId, Map.of("roleId", roleId), actor);
        authorizationServices.authorizationChanged();
    }

    @Transactional(readOnly = true)
    public List<UserRoleView> userRoles(UUID userIdOrNull) {
        if (userIdOrNull == null) {
            return jdbcTemplate.query(
                    "select id, user_id, role_id, valid_from, valid_to, reason, revoked_at, revoked_by, revoked_reason, version from sys.auth_user_role order by created_at desc, id",
                    this::userRoleView);
        }
        return jdbcTemplate.query(
                "select id, user_id, role_id, valid_from, valid_to, reason, revoked_at, revoked_by, revoked_reason, version from sys.auth_user_role where user_id = ? order by created_at desc, id",
                this::userRoleView,
                userIdOrNull);
    }

    @Transactional
    public UserRoleView createUserRole(CreateUserRoleCommand command) {
        if (command.validTo() != null && command.validTo().isBefore(command.validFrom())) {
            throw new BizException(AuthzErrors.INVALID_ROLE_COMMAND);
        }
        userQueryApi
                .user(command.userId())
                .filter(user -> user.active())
                .orElseThrow(() -> new BizException(AuthzErrors.INVALID_ROLE_COMMAND));
        RoleView role = findRole(command.roleId());
        if (!role.enabled()) {
            throw new BizException(AuthzErrors.INVALID_ROLE_COMMAND);
        }
        requireText(command.reason(), 200);
        UUID id = ids.newId();
        CurrentUser actor = currentUserApi.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.auth_user_role (id, created_at, created_by, updated_at, updated_by, version, user_id, role_id, valid_from, valid_to, reason) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?)",
                id,
                now,
                actor.id(),
                now,
                actor.id(),
                command.userId(),
                command.roleId(),
                command.validFrom(),
                command.validTo(),
                command.reason().strip());
        audit(
                "authz.user-role.create",
                "新增用户例外授权",
                id,
                Map.of(
                        "userId",
                        command.userId(),
                        "roleId",
                        command.roleId(),
                        "reason",
                        command.reason().strip()),
                actor);
        authorizationServices.authorizationChanged();
        return findUserRole(id);
    }

    @Transactional
    public void revokeUserRole(UUID id, RevokeUserRoleCommand command) {
        requireText(command.reason(), 200);
        UserRoleView current = findUserRoleForUpdate(id);
        checkVersion(current.version(), command.version());
        if (current.revokedAt() != null) {
            return;
        }
        CurrentUser actor = currentUserApi.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbcTemplate.update(
                        "update sys.auth_user_role set revoked_at = ?, revoked_by = ?, revoked_reason = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and revoked_at is null",
                        now,
                        actor.id(),
                        command.reason().strip(),
                        now,
                        actor.id(),
                        id,
                        command.version());
        requireUpdated(updated);
        audit(
                "authz.user-role.revoke",
                "撤销用户例外授权",
                id,
                Map.of(
                        "userId",
                        current.userId(),
                        "roleId",
                        current.roleId(),
                        "reason",
                        command.reason().strip()),
                actor);
        authorizationServices.authorizationChanged();
    }

    @Transactional(readOnly = true)
    public SimulationResult simulate(UUID userId, String docType) {
        UserRef user =
                userQueryApi
                        .user(userId)
                        .filter(UserRef::active)
                        .orElseThrow(() -> new BizException(AuthzErrors.INVALID_ROLE_COMMAND));
        var scope = authorizationServices.scopeOf(user.id(), docType, false);
        return new SimulationResult(
                user.id(),
                docType,
                authorizationServices.authorities(user.id()),
                scope.grants(),
                scope.participantDocIds().size());
    }

    private void advanceRoleVersion(RoleView role, long version, CurrentUser actor) {
        int updated =
                jdbcTemplate.update(
                        "update sys.auth_role set updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                        OffsetDateTime.now(clock),
                        actor.id(),
                        role.id(),
                        version);
        requireUpdated(updated);
    }

    private RoleView findRole(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, code, name, builtin, description, enabled, version from sys.auth_role where id = ?",
                        this::roleView,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(AuthzErrors.ROLE_NOT_FOUND));
    }

    private RoleView findRoleForUpdate(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, code, name, builtin, description, enabled, version from sys.auth_role where id = ? for update",
                        this::roleView,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(AuthzErrors.ROLE_NOT_FOUND));
    }

    private void requireRole(UUID id) {
        if (jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.auth_role where id = ?)",
                        Boolean.class,
                        id)
                != Boolean.TRUE) {
            throw new BizException(AuthzErrors.ROLE_NOT_FOUND);
        }
    }

    private ScopeRuleView findScopeRuleForUpdate(UUID roleId, UUID ruleId) {
        return jdbcTemplate
                .query(
                        "select id, role_id, access, doc_types, org_scope, org_ids, specialty_scope, specialty_codes, domain_scope, domain_codes, remark, enabled, version from sys.auth_scope_rule where id = ? and role_id = ? for update",
                        this::scopeRuleView,
                        ruleId,
                        roleId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(AuthzErrors.SCOPE_RULE_NOT_FOUND));
    }

    private ScopeRuleView findScopeRule(UUID roleId, UUID ruleId) {
        return jdbcTemplate
                .query(
                        "select id, role_id, access, doc_types, org_scope, org_ids, specialty_scope, specialty_codes, domain_scope, domain_codes, remark, enabled, version from sys.auth_scope_rule where id = ? and role_id = ?",
                        this::scopeRuleView,
                        ruleId,
                        roleId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(AuthzErrors.SCOPE_RULE_NOT_FOUND));
    }

    private UserRoleView findUserRole(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, user_id, role_id, valid_from, valid_to, reason, revoked_at, revoked_by, revoked_reason, version from sys.auth_user_role where id = ?",
                        this::userRoleView,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(AuthzErrors.USER_ROLE_NOT_FOUND));
    }

    private UserRoleView findUserRoleForUpdate(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, user_id, role_id, valid_from, valid_to, reason, revoked_at, revoked_by, revoked_reason, version from sys.auth_user_role where id = ? for update",
                        this::userRoleView,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(AuthzErrors.USER_ROLE_NOT_FOUND));
    }

    private RoleView roleView(java.sql.ResultSet rs, int rowNum) throws SQLException {
        return new RoleView(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                rs.getString("name"),
                rs.getBoolean("builtin"),
                rs.getString("description"),
                rs.getBoolean("enabled"),
                rs.getLong("version"));
    }

    private ScopeRuleView scopeRuleView(java.sql.ResultSet rs, int rowNum) throws SQLException {
        return new ScopeRuleView(
                rs.getObject("id", UUID.class),
                rs.getObject("role_id", UUID.class),
                rs.getString("access"),
                stringArray(rs.getArray("doc_types")),
                rs.getString("org_scope"),
                uuidArray(rs.getArray("org_ids")),
                rs.getString("specialty_scope"),
                stringArray(rs.getArray("specialty_codes")),
                rs.getString("domain_scope"),
                stringArray(rs.getArray("domain_codes")),
                rs.getString("remark"),
                rs.getBoolean("enabled"),
                rs.getLong("version"));
    }

    private UserRoleView userRoleView(java.sql.ResultSet rs, int rowNum) throws SQLException {
        return new UserRoleView(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getObject("role_id", UUID.class),
                rs.getObject("valid_from", LocalDate.class),
                rs.getObject("valid_to", LocalDate.class),
                rs.getString("reason"),
                rs.getObject("revoked_at", OffsetDateTime.class),
                rs.getObject("revoked_by", UUID.class),
                rs.getString("revoked_reason"),
                rs.getLong("version"));
    }

    private record PermissionRow(
            String code,
            String moduleCode,
            String name,
            String type,
            String parentCode,
            int sort) {}

    private static final class PermissionBuilder {
        private static final Comparator<PermissionBuilder> ORDER =
                Comparator.comparingInt((PermissionBuilder item) -> item.row.sort())
                        .thenComparing(item -> item.row.code());

        private final PermissionRow row;
        private final List<PermissionBuilder> children = new ArrayList<>();

        private PermissionBuilder(PermissionRow row) {
            this.row = row;
        }

        private PermissionNode toNode(Set<String> ancestors) {
            if (ancestors.contains(row.code())) {
                return new PermissionNode(
                        row.code(),
                        row.moduleCode(),
                        row.name(),
                        row.type(),
                        row.parentCode(),
                        row.sort(),
                        List.of());
            }
            Set<String> next = new LinkedHashSet<>(ancestors);
            next.add(row.code());
            return new PermissionNode(
                    row.code(),
                    row.moduleCode(),
                    row.name(),
                    row.type(),
                    row.parentCode(),
                    row.sort(),
                    children.stream().sorted(ORDER).map(child -> child.toNode(next)).toList());
        }
    }

    private void validateScopeRule(ScopeRuleCommand command) {
        if (!Set.of("READ", "WRITE").contains(command.access())
                || !Set.of(
                                "NONE",
                                "SELF_ORG",
                                "SELF_ORG_TREE",
                                "POST_ORG_TREE",
                                "RESTRICTED_ORG",
                                "SPECIFIED",
                                "ALL")
                        .contains(command.orgScope())
                || !Set.of("ALL", "OWN", "SPECIFIED").contains(command.specialtyScope())
                || !Set.of("ALL", "SPECIFIED").contains(command.domainScope())) {
            throw new BizException(AuthzErrors.INVALID_ROLE_COMMAND);
        }
        if ("SPECIFIED".equals(command.orgScope())
                        && (command.orgIds() == null || command.orgIds().isEmpty())
                || "SPECIFIED".equals(command.specialtyScope())
                        && command.specialtyCodes().isEmpty()
                || "SPECIFIED".equals(command.domainScope()) && command.domainCodes().isEmpty()) {
            throw new BizException(AuthzErrors.INVALID_ROLE_COMMAND);
        }
        requireLength(command.remark(), 200);
        if (command.docTypes() != null
                        && command.docTypes().stream()
                                .anyMatch(
                                        value ->
                                                value == null
                                                        || value.isBlank()
                                                        || value.length() > 40) // hardcode-ok: 与
                // auth_scope_rule.doc_types
                // 字段长度一致
                || command.specialtyCodes().stream()
                        .anyMatch(
                                value ->
                                        value == null
                                                || value.isBlank()
                                                || value.length() > 32) // hardcode-ok: 与
                // auth_scope_rule.specialty_codes
                // 字段长度一致
                || command.domainCodes().stream()
                        .anyMatch(
                                value ->
                                        value == null
                                                || value.isBlank()
                                                || value.length() > 32)) { // hardcode-ok: 与
            // auth_scope_rule.domain_codes
            // 字段长度一致
            throw new BizException(AuthzErrors.INVALID_ROLE_COMMAND);
        }
    }

    private void checkVersion(long current, long requested) {
        if (current != requested) {
            throw new BizException(AuthzErrors.STALE_VERSION);
        }
    }

    private void requireUpdated(int updated) {
        if (updated != 1) {
            throw new BizException(AuthzErrors.STALE_VERSION);
        }
    }

    private void audit(String action, String summary, UUID id, Object detail, CurrentUser actor) {
        auditApi.log(
                new AuditCommand(
                        "SECURITY",
                        action,
                        "authz",
                        "AUTH_ROLE",
                        id,
                        actor.id(),
                        actor.username(),
                        summary,
                        detail));
    }

    private static void requireText(String value, int maxLength) {
        if (value == null || value.isBlank() || value.strip().length() > maxLength) {
            throw new BizException(AuthzErrors.INVALID_ROLE_COMMAND);
        }
    }

    private static void requireLength(String value, int maxLength) {
        if (value != null && value.length() > maxLength) {
            throw new BizException(AuthzErrors.INVALID_ROLE_COMMAND);
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private static Set<String> normalizedStrings(Collection<String> values) {
        if (values == null || values.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new BizException(AuthzErrors.INVALID_ROLE_COMMAND);
        }
        return values.stream()
                .map(String::strip)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static <T> Set<T> normalizedValues(Set<T> values) {
        if (values == null || values.stream().anyMatch(value -> value == null)) {
            throw new BizException(AuthzErrors.INVALID_ROLE_COMMAND);
        }
        return Set.copyOf(values);
    }

    private static void setArray(
            Connection connection,
            PreparedStatement statement,
            int index,
            Collection<?> values,
            String type)
            throws SQLException {
        if (values == null) {
            statement.setNull(index, Types.ARRAY);
            return;
        }
        statement.setArray(index, connection.createArrayOf(type, values.toArray()));
    }

    private static List<String> stringArray(java.sql.Array array) {
        if (array == null) {
            return null;
        }
        try {
            return List.of((String[]) array.getArray());
        } catch (SQLException exception) {
            throw new IllegalStateException("读取编码范围失败", exception);
        }
    }

    private static List<UUID> uuidArray(java.sql.Array array) {
        if (array == null) {
            return null;
        }
        try {
            Object[] values = (Object[]) array.getArray();
            List<UUID> ids = new ArrayList<>(values.length);
            for (Object value : values) {
                ids.add(value instanceof UUID uuid ? uuid : UUID.fromString(value.toString()));
            }
            return List.copyOf(ids);
        } catch (SQLException exception) {
            throw new IllegalStateException("读取组织范围失败", exception);
        }
    }

    public record CreateRoleCommand(String code, String name, String description) {}

    public record UpdateRoleCommand(long version, String name, String description) {}

    public record RoleView(
            UUID id,
            String code,
            String name,
            boolean builtin,
            String description,
            boolean enabled,
            long version) {}

    public record PermissionNode(
            String code,
            String moduleCode,
            String name,
            String type,
            String parentCode,
            int sort,
            List<PermissionNode> children) {
        public PermissionNode {
            children = List.copyOf(children);
        }
    }

    public record ReplacePermissionsCommand(long version, Set<String> permissionCodes) {}

    public record ReplacePostsCommand(long version, Set<UUID> postIds) {}

    public record ScopeRuleCommand(
            long version,
            String access,
            List<String> docTypes,
            String orgScope,
            List<UUID> orgIds,
            String specialtyScope,
            List<String> specialtyCodes,
            String domainScope,
            List<String> domainCodes,
            String remark) {
        public ScopeRuleCommand {
            docTypes = docTypes == null ? null : List.copyOf(docTypes);
            orgIds = orgIds == null ? null : List.copyOf(orgIds);
            specialtyCodes = specialtyCodes == null ? List.of() : List.copyOf(specialtyCodes);
            domainCodes = domainCodes == null ? List.of() : List.copyOf(domainCodes);
        }
    }

    public record ScopeRuleView(
            UUID id,
            UUID roleId,
            String access,
            List<String> docTypes,
            String orgScope,
            List<UUID> orgIds,
            String specialtyScope,
            List<String> specialtyCodes,
            String domainScope,
            List<String> domainCodes,
            String remark,
            boolean enabled,
            long version) {}

    public record CreateUserRoleCommand(
            UUID userId, UUID roleId, LocalDate validFrom, LocalDate validTo, String reason) {}

    public record RevokeUserRoleCommand(long version, String reason) {}

    public record UserRoleView(
            UUID id,
            UUID userId,
            UUID roleId,
            LocalDate validFrom,
            LocalDate validTo,
            String reason,
            OffsetDateTime revokedAt,
            UUID revokedBy,
            String revokedReason,
            long version) {}

    public record SimulationResult(
            UUID userId,
            String docType,
            List<String> permissions,
            List<ScopeGrant> grants,
            int participantDocumentCount) {
        public SimulationResult {
            permissions = List.copyOf(permissions);
            grants = List.copyOf(grants);
        }
    }
}

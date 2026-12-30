package com.plant.eam.authz.app;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.plant.eam.authz.api.AuthzChanged;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.authz.api.ParticipantApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.PermissionDef;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.authz.domain.AuthzErrors;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.common.module.ModuleMenuDef;
import com.plant.eam.common.security.AuthorityProvider;
import com.plant.eam.common.security.AuthorizationSnapshot;
import com.plant.eam.common.security.DocScopeApi;
import com.plant.eam.common.security.DocumentScope;
import com.plant.eam.common.security.NavigationItem;
import com.plant.eam.common.security.NavigationProvider;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.ScopeGrant;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.org.api.OrgAccessDataChanged;
import com.plant.eam.org.api.OrgQueryApi;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
class AuthorizationServices
        implements PermissionApi,
                com.plant.eam.authz.api.RoleMembershipApi,
                ParticipantApi,
                UserScopeApi,
                DataScopeChecker,
                AuthorityProvider,
                NavigationProvider {

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final UserQueryApi userQueryApi;
    private final CurrentUserApi currentUserApi;
    private final OrgQueryApi orgQueryApi;
    private final ModuleStatusApi moduleStatusApi;
    private final List<DocScopeApi> docScopeApis;
    private final Clock clock;
    private final ApplicationEventPublisher eventPublisher;
    private final Cache<ScopeCacheKey, ScopeFilter> scopeCache =
            Caffeine.newBuilder()
                    .maximumSize(10_000)
                    .expireAfterAccess(Duration.ofMinutes(10))
                    .build();

    AuthorizationServices(
            JdbcTemplate jdbcTemplate,
            UserQueryApi userQueryApi,
            CurrentUserApi currentUserApi,
            OrgQueryApi orgQueryApi,
            ModuleStatusApi moduleStatusApi,
            // 单据实现会依赖通知和实时权限。延迟解析实现集合，实际核权仍走完整范围判定。
            List<DocScopeApi> docScopeApis,
            Clock clock,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.userQueryApi = userQueryApi;
        this.currentUserApi = currentUserApi;
        this.orgQueryApi = orgQueryApi;
        this.moduleStatusApi = moduleStatusApi;
        this.docScopeApis = docScopeApis;
        this.clock = clock;
        this.eventPublisher = eventPublisher;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AuthorizationSnapshot snapshot(UUID userId) {
        long version = authorizationVersion();
        Optional<UserRef> user = userQueryApi.user(userId).filter(UserRef::active);
        if (user.isEmpty()) {
            return new AuthorizationSnapshot(version, List.of());
        }
        List<UUID> roleIds = roleIds(userId);
        if (roleIds.isEmpty()) {
            return new AuthorizationSnapshot(version, List.of());
        }
        List<String> permissions =
                namedJdbc.queryForList(
                        "select distinct rp.permission_code from sys.auth_role_permission rp join sys.auth_role r on r.id = rp.role_id join sys.auth_permission p on p.code = rp.permission_code where rp.role_id in (:roleIds) and r.enabled = true and p.deprecated = false order by rp.permission_code",
                        new MapSqlParameterSource("roleIds", roleIds),
                        String.class);
        return new AuthorizationSnapshot(version, permissions);
    }

    @Override
    public List<String> authorities(UUID userId) {
        return snapshot(userId).permissions();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean has(UUID userId, String permissionCode) {
        return authorities(userId).contains(permissionCode);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserRef> usersWithPermission(String permissionCode, UUID orgScopeOrNull) {
        return userQueryApi.activeUsers().stream()
                .filter(UserRef::active)
                .filter(
                        user ->
                                orgScopeOrNull == null
                                        || user.orgUnitId() != null
                                                && orgQueryApi.isUnder(
                                                        user.orgUnitId(), orgScopeOrNull))
                .filter(user -> has(user.id(), permissionCode))
                .toList();
    }

    @Override
    @Transactional
    public void register(Collection<PermissionDef> permissions) {
        for (PermissionDef permission : permissions) {
            jdbcTemplate.update(
                    "insert into sys.auth_permission (code, module_code, name, perm_type, parent_code, sort, deprecated, synced_at) values (?, ?, ?, ?, ?, ?, false, ?) on conflict (code) do update set module_code = excluded.module_code, name = excluded.name, perm_type = excluded.perm_type, parent_code = excluded.parent_code, sort = excluded.sort, deprecated = false, synced_at = excluded.synced_at",
                    permission.code(),
                    permission.moduleCode(),
                    permission.name(),
                    permission.type(),
                    permission.parentCode(),
                    permission.sort(),
                    OffsetDateTime.now(clock));
        }
        List<String> codes = permissions.stream().map(PermissionDef::code).distinct().toList();
        jdbcTemplate.update(
                connection -> {
                    var statement =
                            connection.prepareStatement(
                                    "update sys.auth_permission set deprecated = true where not (code = any (?)) and deprecated = false");
                    statement.setArray(
                            1, connection.createArrayOf("varchar", codes.toArray(String[]::new)));
                    return statement;
                });
        if (!permissions.isEmpty()) {
            authorizationChanged();
        }
    }

    @Override
    @Transactional
    public void registerMenus(Collection<ModuleMenuDef> menus) {
        for (ModuleMenuDef menu : menus) {
            jdbcTemplate.update(
                    "insert into sys.auth_menu (code, module_code, parent_code, name, route_path, icon, permission_code, sort, deprecated) values (?, ?, ?, ?, ?, ?, ?, ?, false) on conflict (code) do update set module_code = excluded.module_code, parent_code = excluded.parent_code, name = excluded.name, route_path = excluded.route_path, icon = excluded.icon, permission_code = excluded.permission_code, sort = excluded.sort, deprecated = false",
                    menu.code(),
                    menu.moduleCode(),
                    menu.parentCode(),
                    menu.name(),
                    menu.routePath(),
                    menu.icon(),
                    menu.permissionCode(),
                    menu.sort());
        }
        List<String> codes = menus.stream().map(ModuleMenuDef::code).distinct().toList();
        jdbcTemplate.update(
                connection -> {
                    var statement =
                            connection.prepareStatement(
                                    "update sys.auth_menu set deprecated = true where not (code = any (?)) and deprecated = false");
                    statement.setArray(
                            1, connection.createArrayOf("varchar", codes.toArray(String[]::new)));
                    return statement;
                });
        authorizationChanged();
    }

    @Override
    @Transactional
    public void add(String docType, UUID docId, UUID userId, String role) {
        userQueryApi
                .user(userId)
                .filter(UserRef::active)
                .orElseThrow(AuthorizationServices::notFound);
        int inserted =
                jdbcTemplate.update(
                        "insert into sys.auth_doc_participant (doc_type, doc_id, user_id, part_role, created_at) values (?, ?, ?, ?, ?) on conflict (doc_type, doc_id, user_id, part_role) do nothing",
                        docType,
                        docId,
                        userId,
                        role,
                        OffsetDateTime.now(clock));
        if (inserted != 0) {
            authorizationChanged();
        }
    }

    @Override
    @Transactional
    public void remove(String docType, UUID docId, UUID userId, String role) {
        int deleted =
                jdbcTemplate.update(
                        "delete from sys.auth_doc_participant where doc_type = ? and doc_id = ? and user_id = ? and part_role = ?",
                        docType,
                        docId,
                        userId,
                        role);
        if (deleted != 0) {
            authorizationChanged();
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserRef> users(String docType, UUID docId, String roleOrNull) {
        List<UUID> userIds =
                jdbcTemplate.query(
                        "select user_id from sys.auth_doc_participant where doc_type = ? and doc_id = ? and (? is null or part_role = ?) order by user_id",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        docType,
                        docId,
                        roleOrNull,
                        roleOrNull);
        return userIds.stream()
                .map(userQueryApi::user)
                .flatMap(Optional::stream)
                .filter(UserRef::active)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ScopeFilter scopeOf(UUID userId, String docType, boolean writeAccess) {
        Optional<UserRef> optionalUser = userQueryApi.user(userId);
        if (optionalUser.isEmpty()) {
            throw notFound();
        }
        UserRef user = optionalUser.get();
        long version = authorizationVersion();
        if (!user.active()) return new ScopeFilter(userId, docType, List.of(), Set.of());
        ScopeCacheKey key =
                new ScopeCacheKey(userId, docType, writeAccess, version, effectiveDate());
        ScopeFilter result =
                scopeCache.get(key, ignored -> computeScope(user, docType, writeAccess));
        if (writeAccess
                && !result.grants().isEmpty()
                && TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            guardCommit(key, result);
        }
        return result;
    }

    // Q-634：日界或授权变动发生在本次办理中时，按原范围复核。锁保持至事务结束。
    private void guardCommit(ScopeCacheKey key, ScopeFilter initial) {
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        Long latest =
                                jdbcTemplate.queryForObject(
                                        "select version from sys.auth_version where id = 1 for share",
                                        Long.class);
                        if (latest == null) throw notFound();
                        if (latest == key.version() && effectiveDate().equals(key.date())) return;
                        var current =
                                userQueryApi
                                        .user(key.userId())
                                        .filter(UserRef::active)
                                        .orElseThrow(AuthorizationServices::notFound);
                        if (!computeScope(current, key.docType(), true)
                                .grants()
                                .containsAll(initial.grants())) throw notFound();
                    }
                });
    }

    @Override
    @Transactional(readOnly = true)
    public void requireRead(String docType, UUID docId) {
        requireScope(docType, docId, false);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean canRead(String docType, UUID docId) {
        try {
            requireScope(docType, docId, false);
            return true;
        } catch (BizException exception) {
            if (exception.status() != CommonErrors.NOT_FOUND.status()) throw exception;
            return false;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public void requireWrite(String docType, UUID docId) {
        requireScope(docType, docId, true);
    }

    @Override
    @Transactional(readOnly = true)
    public List<NavigationItem> menus(UUID userId, Collection<String> permissions) {
        Set<String> grantedPermissions = Set.copyOf(permissions);
        List<MenuRow> rows =
                jdbcTemplate.query(
                        "select code, module_code, parent_code, name, route_path, icon, permission_code, sort from sys.auth_menu where deprecated = false order by sort, code",
                        (rs, rowNum) ->
                                new MenuRow(
                                        rs.getString("code"),
                                        rs.getString("module_code"),
                                        rs.getString("parent_code"),
                                        rs.getString("name"),
                                        rs.getString("route_path"),
                                        rs.getString("icon"),
                                        rs.getString("permission_code"),
                                        rs.getInt("sort")));
        Map<String, MenuNode> visible =
                rows.stream()
                        .filter(row -> moduleStatusApi.isEnabled(row.moduleCode()))
                        .filter(
                                row ->
                                        row.permissionCode() == null
                                                || grantedPermissions.contains(
                                                        row.permissionCode()))
                        .collect(Collectors.toMap(MenuRow::code, MenuNode::new));
        List<MenuNode> roots = new ArrayList<>();
        for (MenuNode node : visible.values()) {
            MenuNode parent = visible.get(node.row.parentCode());
            if (parent == null || parent == node) {
                roots.add(node);
            } else {
                parent.children.add(node);
            }
        }
        return roots.stream().sorted(MenuNode.ORDER).map(node -> node.toItem(Set.of())).toList();
    }

    long currentAuthorizationVersion() {
        return authorizationVersion();
    }

    void authorizationChanged() {
        long version =
                jdbcTemplate.queryForObject(
                        "update sys.auth_version set version = version + 1 where id = 1 returning version",
                        Long.class);
        scopeCache.invalidateAll();
        eventPublisher.publishEvent(new AuthzChanged(version, OffsetDateTime.now(clock)));
    }

    @EventListener
    @Transactional
    void onOrganizationAccessDataChanged(OrgAccessDataChanged event) {
        authorizationChanged();
    }

    private ScopeFilter computeScope(UserRef user, String docType, boolean writeAccess) {
        // Q-280：无人员档案的 SYSTEM 初始管理员不拥有业务范围或单据参与范围。
        if (user.personId() == null)
            return new ScopeFilter(user.id(), docType, List.of(), Set.of());
        List<UUID> roles = roleIds(user.id());
        List<ScopeGrant> grants = new ArrayList<>();
        if (!roles.isEmpty()) {
            MapSqlParameterSource parameters =
                    new MapSqlParameterSource("roleIds", roles)
                            .addValue("docType", docType)
                            .addValue("writeAccess", writeAccess);
            List<ScopeRule> rules =
                    namedJdbc.query(
                            "select org_scope, org_ids, specialty_scope, specialty_codes, domain_scope, domain_codes from sys.auth_scope_rule where enabled = true and role_id in (:roleIds) and (doc_types is null or :docType = any(doc_types)) and (:writeAccess = false or access = 'WRITE')",
                            parameters,
                            (rs, rowNum) ->
                                    new ScopeRule(
                                            rs.getString("org_scope"),
                                            uuidArray(rs.getArray("org_ids")),
                                            rs.getString("specialty_scope"),
                                            stringArray(rs.getArray("specialty_codes")),
                                            rs.getString("domain_scope"),
                                            stringArray(rs.getArray("domain_codes"))));
            for (ScopeRule rule : rules) {
                grants.add(scopeGrant(user, rule));
            }
        }
        Set<UUID> participants =
                writeAccess
                        ? Set.of()
                        : Set.copyOf(
                                jdbcTemplate.query(
                                        "select doc_id from sys.auth_doc_participant where user_id = ? and doc_type = ?",
                                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                                        user.id(),
                                        docType));
        return new ScopeFilter(user.id(), docType, grants, participants);
    }

    private ScopeGrant scopeGrant(UserRef user, ScopeRule rule) {
        Set<UUID> orgIds = new LinkedHashSet<>();
        boolean allOrganizations = false;
        switch (rule.orgScope()) {
            case "ALL" -> allOrganizations = true;
            case "SELF_ORG" -> addIfPresent(orgIds, user.orgUnitId());
            case "SELF_ORG_TREE" -> addTree(orgIds, user.orgUnitId());
            case "POST_ORG_TREE" ->
                    orgQueryApi
                            .currentPostOrgUnitIds(user.personId())
                            .forEach(unit -> addTree(orgIds, unit));
            case "RESTRICTED_ORG" -> {
                if (user.restrictedOrgId() != null) {
                    addTree(orgIds, user.restrictedOrgId());
                }
            }
            case "SPECIFIED" -> {
                if (rule.orgIds() != null) {
                    for (UUID orgId : rule.orgIds()) {
                        addTree(orgIds, orgId);
                    }
                }
            }
            case "NONE" -> {}
            default -> throw new BizException(AuthzErrors.UNKNOWN_ORGANIZATION_SCOPE);
        }

        Set<String> specialtyCodes = new LinkedHashSet<>();
        boolean allSpecialties = false;
        switch (rule.specialtyScope()) {
            case "ALL" -> allSpecialties = true;
            case "OWN" -> specialtyCodes.addAll(orgQueryApi.specialtyCodes(user.personId()));
            case "SPECIFIED" -> addAll(specialtyCodes, rule.specialtyCodes());
            default -> throw new BizException(AuthzErrors.UNKNOWN_SPECIALTY_SCOPE);
        }

        Set<String> domainCodes = new LinkedHashSet<>();
        boolean allDomains = false;
        switch (rule.domainScope()) {
            case "ALL" -> allDomains = true;
            case "SPECIFIED" -> addAll(domainCodes, rule.domainCodes());
            default -> throw new BizException(AuthzErrors.UNKNOWN_DOMAIN_SCOPE);
        }
        return new ScopeGrant(
                orgIds, allOrganizations, specialtyCodes, allSpecialties, domainCodes, allDomains);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean canReadForDelivery(UUID userId, String docType, UUID docId) {
        if (userId == null || docId == null) return false;
        try {
            requireScope(docType, docId, false, userId);
            return true;
        } catch (BizException exception) {
            if (exception.status() != CommonErrors.NOT_FOUND.status()) throw exception;
            return false;
        }
    }

    private void requireScope(String docType, UUID docId, boolean writeAccess) {
        requireScope(docType, docId, writeAccess, currentUserApi.current().id());
    }

    private void requireScope(String docType, UUID docId, boolean writeAccess, UUID userId) {
        if (userQueryApi
                .user(userId)
                .filter(UserRef::active)
                .filter(user -> user.personId() != null)
                .isEmpty()) {
            throw notFound();
        }
        if (!writeAccess && isParticipant(docType, docId, userId)) {
            return;
        }
        ScopeFilter filter = scopeOf(userId, docType, writeAccess);
        Optional<DocumentScope> documentScope =
                docScopeApis.stream()
                        .filter(provider -> provider.docType().equals(docType))
                        .findFirst()
                        .flatMap(provider -> provider.scopeOf(docId));
        if (documentScope.isEmpty()
                || !filter.includesDocument(docId, documentScope.get(), writeAccess)) {
            throw notFound();
        }
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isParticipant(String docType, UUID docId, UUID userId) {
        Boolean found =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.auth_doc_participant where doc_type = ? and doc_id = ? and user_id = ?)",
                        Boolean.class,
                        docType,
                        docId,
                        userId);
        return Boolean.TRUE.equals(found);
    }

    @Override
    public boolean holds(UUID userId, UUID roleId) {
        return roleId != null && roleIds(userId).contains(roleId);
    }

    private List<UUID> roleIds(UUID userId) {
        Optional<UserRef> optionalUser = userQueryApi.user(userId).filter(UserRef::active);
        if (optionalUser.isEmpty()) {
            return List.of();
        }
        UserRef user = optionalUser.get();
        LocalDate today = effectiveDate();
        List<UUID> roles = new ArrayList<>();
        if (user.personId() != null)
            roles.addAll(
                    jdbcTemplate.query(
                            "select id from sys.auth_role where code = 'BASE' and builtin = true and enabled = true",
                            (rs, rowNum) -> rs.getObject(1, UUID.class)));
        List<UUID> postIds =
                user.personId() == null ? List.of() : orgQueryApi.currentPostIds(user.personId());
        if (!postIds.isEmpty()) {
            roles.addAll(
                    namedJdbc.queryForList(
                            "select distinct assignment.role_id from sys.auth_post_role assignment join sys.auth_role role on role.id = assignment.role_id where assignment.post_id in (:postIds) and role.enabled = true",
                            new MapSqlParameterSource("postIds", postIds),
                            UUID.class));
        }
        roles.addAll(
                jdbcTemplate.query(
                        "select assignment.role_id from sys.auth_user_role assignment join sys.auth_role role on role.id = assignment.role_id where assignment.user_id = ? and assignment.revoked_at is null and assignment.valid_from <= ? and (assignment.valid_to is null or assignment.valid_to >= ?) and role.enabled = true",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        userId,
                        today,
                        today));
        return roles.stream().distinct().toList();
    }

    private long authorizationVersion() {
        Long version =
                jdbcTemplate.queryForObject(
                        "select version from sys.auth_version where id = 1", Long.class);
        if (version == null) {
            throw new IllegalStateException("全局权限版本未初始化");
        }
        return version;
    }

    private void addTree(Set<UUID> target, UUID rootId) {
        if (rootId != null) {
            target.addAll(orgQueryApi.unitsInTree(rootId));
        }
    }

    private static UUID[] uuidArray(java.sql.Array value) {
        if (value == null) {
            return null;
        }
        try {
            Object[] values = (Object[]) value.getArray();
            UUID[] result = new UUID[values.length];
            for (int index = 0; index < values.length; index++) {
                Object item = values[index];
                result[index] = item instanceof UUID uuid ? uuid : UUID.fromString(item.toString());
            }
            return result;
        } catch (java.sql.SQLException exception) {
            throw new IllegalStateException("读取组织范围失败", exception);
        }
    }

    private static String[] stringArray(java.sql.Array value) {
        if (value == null) {
            return null;
        }
        try {
            return (String[]) value.getArray();
        } catch (java.sql.SQLException exception) {
            throw new IllegalStateException("读取编码范围失败", exception);
        }
    }

    private static void addIfPresent(Set<UUID> target, UUID value) {
        if (value != null) {
            target.add(value);
        }
    }

    private static void addAll(Set<String> target, String[] values) {
        if (values != null) {
            for (String value : values) {
                target.add(value);
            }
        }
    }

    private static BizException notFound() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private LocalDate effectiveDate() {
        return LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
    }

    private record ScopeCacheKey(
            UUID userId, String docType, boolean writeAccess, long version, LocalDate date) {}

    private record ScopeRule(
            String orgScope,
            UUID[] orgIds,
            String specialtyScope,
            String[] specialtyCodes,
            String domainScope,
            String[] domainCodes) {}

    private record MenuRow(
            String code,
            String moduleCode,
            String parentCode,
            String name,
            String routePath,
            String icon,
            String permissionCode,
            int sort) {}

    private static final class MenuNode {
        private static final Comparator<MenuNode> ORDER =
                Comparator.comparingInt((MenuNode node) -> node.row.sort())
                        .thenComparing(node -> node.row.code());

        private final MenuRow row;
        private final List<MenuNode> children = new ArrayList<>();

        private MenuNode(MenuRow row) {
            this.row = row;
        }

        private NavigationItem toItem(Set<String> parents) {
            if (parents.contains(row.code())) {
                return new NavigationItem(
                        row.code(),
                        row.parentCode(),
                        row.name(),
                        row.routePath(),
                        row.icon(),
                        row.permissionCode(),
                        row.sort(),
                        List.of());
            }
            Set<String> nextParents = new LinkedHashSet<>(parents);
            nextParents.add(row.code());
            List<NavigationItem> childItems =
                    children.stream()
                            .sorted(ORDER)
                            .map(child -> child.toItem(nextParents))
                            .toList();
            return new NavigationItem(
                    row.code(),
                    row.parentCode(),
                    row.name(),
                    row.routePath(),
                    row.icon(),
                    row.permissionCode(),
                    row.sort(),
                    childItems);
        }
    }
}

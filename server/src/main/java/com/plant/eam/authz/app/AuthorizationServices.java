package com.plant.eam.authz.app;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.authz.api.DocScopeApi;
import com.plant.eam.authz.api.ParticipantApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.PermissionDef;
import com.plant.eam.authz.api.ScopeFilter;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.authz.domain.AuthzErrors;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.security.AuthorityProvider;
import com.plant.eam.common.web.BizException;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.org.api.OrgQueryApi;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AuthorizationServices
        implements PermissionApi,
                ParticipantApi,
                UserScopeApi,
                DataScopeChecker,
                AuthorityProvider {

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final UserQueryApi userQueryApi;
    private final CurrentUserApi currentUserApi;
    private final OrgQueryApi orgQueryApi;
    private final List<DocScopeApi> docScopeApis;
    private final Clock clock;

    AuthorizationServices(
            JdbcTemplate jdbcTemplate,
            UserQueryApi userQueryApi,
            CurrentUserApi currentUserApi,
            OrgQueryApi orgQueryApi,
            List<DocScopeApi> docScopeApis,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.userQueryApi = userQueryApi;
        this.currentUserApi = currentUserApi;
        this.orgQueryApi = orgQueryApi;
        this.docScopeApis = docScopeApis;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> authorities(UUID userId) {
        if (userQueryApi.user(userId).filter(UserRef::active).isEmpty()) {
            return List.of();
        }
        List<UUID> roleIds = roleIds(userId);
        if (roleIds.isEmpty()) {
            return List.of();
        }
        return namedJdbc.queryForList(
                "select distinct rp.permission_code from sys.auth_role_permission rp join sys.auth_role r on r.id = rp.role_id where rp.role_id in (:roleIds) and r.enabled = true and not exists (select 1 from sys.auth_permission p where p.code = rp.permission_code and p.deprecated = true)",
                new MapSqlParameterSource("roleIds", roleIds),
                String.class);
    }

    @Override
    public boolean has(UUID userId, String permissionCode) {
        return authorities(userId).contains(permissionCode);
    }

    @Override
    @Transactional
    public void register(Collection<PermissionDef> permissions) {
        for (PermissionDef permission : permissions) {
            jdbcTemplate.update(
                    "insert into sys.auth_permission (code, module_code, name, perm_type, synced_at) values (?, ?, ?, ?, ?) on conflict (code) do update set module_code = excluded.module_code, name = excluded.name, perm_type = excluded.perm_type, deprecated = false, synced_at = excluded.synced_at",
                    permission.code(),
                    permission.moduleCode(),
                    permission.name(),
                    permission.type(),
                    java.time.OffsetDateTime.now(clock));
        }
    }

    @Override
    @Transactional
    public void add(String docType, UUID docId, UUID userId, String role) {
        jdbcTemplate.update(
                "insert into sys.auth_doc_participant (doc_type, doc_id, user_id, part_role, created_at) values (?, ?, ?, ?, ?) on conflict (doc_type, doc_id, user_id, part_role) do nothing",
                docType,
                docId,
                userId,
                role,
                java.time.OffsetDateTime.now(clock));
    }

    @Override
    @Transactional(readOnly = true)
    public ScopeFilter scopeOf(UUID userId, String docType, boolean writeAccess) {
        UserRef user = userQueryApi.user(userId).orElseThrow(AuthorizationServices::notFound);
        List<UUID> roleIds = roleIds(userId);
        if (roleIds.isEmpty()) {
            return new ScopeFilter(userId, docType, Set.of(), false);
        }
        MapSqlParameterSource parameters =
                new MapSqlParameterSource("roleIds", roleIds)
                        .addValue("docType", docType)
                        .addValue("writeAccess", writeAccess);
        List<ScopeRule> rules =
                namedJdbc.query(
                        "select org_scope, org_ids from sys.auth_scope_rule where role_id in (:roleIds) and (doc_types is null or :docType = any(doc_types)) and (:writeAccess = false or access = 'WRITE')",
                        parameters,
                        (rs, rowNum) ->
                                new ScopeRule(
                                        rs.getString("org_scope"),
                                        uuidArray(rs.getArray("org_ids"))));

        Set<UUID> orgIds = new LinkedHashSet<>();
        boolean all = false;
        for (ScopeRule rule : rules) {
            switch (rule.orgScope()) {
                case "ALL" -> all = true;
                case "SELF_ORG" -> addIfPresent(orgIds, user.orgUnitId());
                case "SELF_ORG_TREE" -> addTree(orgIds, user.orgUnitId());
                case "POST_ORG_TREE" ->
                        orgQueryApi
                                .currentPostOrgUnitIds(user.personId())
                                .forEach(unit -> addTree(orgIds, unit));
                case "RESTRICTED_ORG" -> addIfPresent(orgIds, user.restrictedOrgId());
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
        }
        return new ScopeFilter(userId, docType, Set.copyOf(orgIds), all);
    }

    @Override
    @Transactional(readOnly = true)
    public void requireRead(String docType, UUID docId) {
        requireScope(docType, docId, false);
    }

    @Override
    @Transactional(readOnly = true)
    public void requireWrite(String docType, UUID docId) {
        requireScope(docType, docId, true);
    }

    private void requireScope(String docType, UUID docId, boolean writeAccess) {
        UUID userId = currentUserApi.current().id();
        if (!writeAccess && isParticipant(docType, docId, userId)) {
            return;
        }
        ScopeFilter filter = scopeOf(userId, docType, writeAccess);
        Optional<UUID> ownerOrg =
                docScopeApis.stream()
                        .filter(provider -> provider.docType().equals(docType))
                        .findFirst()
                        .flatMap(provider -> provider.ownerOrgId(docId));
        if (ownerOrg.isEmpty()
                || (!filter.allOrganizations() && !filter.orgIds().contains(ownerOrg.get()))) {
            throw notFound();
        }
    }

    private boolean isParticipant(String docType, UUID docId, UUID userId) {
        Integer count =
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.auth_doc_participant where doc_type = ? and doc_id = ? and user_id = ?",
                        Integer.class,
                        docType,
                        docId,
                        userId);
        return count != null && count > 0;
    }

    private List<UUID> roleIds(UUID userId) {
        Optional<UserRef> optionalUser = userQueryApi.user(userId);
        if (optionalUser.isEmpty()) {
            return List.of();
        }
        UserRef user = optionalUser.get();
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
        List<UUID> roleIds = new ArrayList<>();
        List<UUID> postIds = orgQueryApi.currentPostIds(user.personId());
        if (!postIds.isEmpty()) {
            roleIds.addAll(
                    namedJdbc.queryForList(
                            "select distinct role_id from sys.auth_post_role where post_id in (:postIds)",
                            new MapSqlParameterSource("postIds", postIds),
                            UUID.class));
        }
        roleIds.addAll(
                jdbcTemplate.query(
                        "select role_id from sys.auth_user_role where user_id = ? and valid_from <= ? and (valid_to is null or valid_to >= ?)",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        userId,
                        today,
                        today));
        return roleIds.stream().distinct().toList();
    }

    private void addTree(Set<UUID> target, UUID rootId) {
        if (rootId == null) {
            return;
        }
        target.addAll(orgQueryApi.unitsInTree(rootId));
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

    private static void addIfPresent(Set<UUID> target, UUID value) {
        if (value != null) {
            target.add(value);
        }
    }

    private static BizException notFound() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private record ScopeRule(String orgScope, UUID[] orgIds) {}
}

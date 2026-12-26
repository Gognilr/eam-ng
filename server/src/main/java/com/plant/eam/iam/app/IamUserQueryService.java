package com.plant.eam.iam.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NavigationProvider;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.api.UserOptionRef;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.org.api.OrgQueryApi;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class IamUserQueryService implements UserQueryApi, CurrentUserApi {

    private final JdbcTemplate jdbcTemplate;
    private final OrgQueryApi orgQueryApi;
    private final ObjectProvider<NavigationProvider> navigationProvider;

    public IamUserQueryService(
            JdbcTemplate jdbcTemplate,
            OrgQueryApi orgQueryApi,
            ObjectProvider<NavigationProvider> navigationProvider) {
        this.jdbcTemplate = jdbcTemplate;
        this.orgQueryApi = orgQueryApi;
        this.navigationProvider = navigationProvider;
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean lockAccount(UUID userId) {
        return !jdbcTemplate
                .query(
                        "select id from sys.iam_user where id = ? for update",
                        (rs, n) -> rs.getObject(1, UUID.class),
                        userId)
                .isEmpty();
    }

    @Override
    public java.util.Set<UUID> activeAccountIds(java.util.Set<UUID> candidates) {
        if (candidates.isEmpty()) return java.util.Set.of();
        return java.util.Set.copyOf(
                jdbcTemplate.query(
                        "select id from sys.iam_user where status='ACTIVE' and id = any (?::uuid[])",
                        (rs, n) -> rs.getObject(1, UUID.class),
                        (Object) candidates.toArray(UUID[]::new)));
    }

    @Override
    public Optional<UserRef> user(UUID userId) {
        return jdbcTemplate
                .query(
                        "select id, person_id, restricted_org_id, status, user_type from sys.iam_user where id = ?",
                        (rs, rowNum) ->
                                new AccountRef(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("person_id", UUID.class),
                                        rs.getObject("restricted_org_id", UUID.class),
                                        rs.getString("status"),
                                        rs.getString("user_type")),
                        userId)
                .stream()
                .findFirst()
                .flatMap(this::toUserRef);
    }

    @Override
    public Optional<String> activeDingtalkUserId(UUID userId) {
        if (userId == null || user(userId).filter(UserRef::active).isEmpty())
            return Optional.empty();
        return jdbcTemplate
                .query(
                        "select dingtalk_user_id from sys.iam_user where id = ? and status = 'ACTIVE'",
                        (rs, row) -> rs.getString("dingtalk_user_id"),
                        userId)
                .stream()
                .filter(value -> value != null && !value.isBlank())
                .findFirst();
    }

    @Override
    public Optional<UserRef> userOfPerson(UUID personId) {
        return jdbcTemplate
                .query(
                        "select id, person_id, restricted_org_id, status, user_type from sys.iam_user where person_id = ?",
                        (rs, rowNum) ->
                                new AccountRef(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("person_id", UUID.class),
                                        rs.getObject("restricted_org_id", UUID.class),
                                        rs.getString("status"),
                                        rs.getString("user_type")),
                        personId)
                .stream()
                .findFirst()
                .flatMap(this::toUserRef);
    }

    @Override
    public List<UserRef> activeUsers() {
        List<AccountRef> accounts =
                jdbcTemplate.query(
                        "select id, person_id, restricted_org_id, status, user_type from sys.iam_user where status = 'ACTIVE' order by id",
                        (rs, rowNum) ->
                                new AccountRef(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("person_id", UUID.class),
                                        rs.getObject("restricted_org_id", UUID.class),
                                        rs.getString("status"),
                                        rs.getString("user_type")));
        return accounts.stream()
                .map(this::toUserRef)
                .flatMap(Optional::stream)
                .filter(UserRef::active)
                .toList();
    }

    @Override
    public List<UserOptionRef> activeUserOptions() {
        return jdbcTemplate
                .query(
                        "select id, person_id, username from sys.iam_user where status = 'ACTIVE' and user_type <> 'SYSTEM' order by username, id",
                        (rs, rowNum) ->
                                new UserOptionAccount(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("person_id", UUID.class),
                                        rs.getString("username")))
                .stream()
                .map(this::toUserOption)
                .flatMap(Optional::stream)
                .toList();
    }

    @Override
    public CurrentUser current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !(authentication.getPrincipal() instanceof UserPrincipal principal)) {
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        }
        List<String> permissions =
                authentication.getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority)
                        .sorted()
                        .toList();
        List<String> menusPermissions = permissions;
        return new CurrentUser(
                principal.userId(),
                principal.getUsername(),
                principal.personId(),
                principal.orgUnitId(),
                principal.mustChangePassword(),
                menusPermissions,
                navigationProvider.getObject().menus(principal.userId(), permissions),
                principal.deviceId(),
                principal.loginType(),
                principal.deviceKind(),
                principal.deviceMode());
    }

    private Optional<UserRef> toUserRef(AccountRef account) {
        if (account.personId() == null) {
            if (!"SYSTEM".equals(account.userType())) return Optional.empty();
            return Optional.of(
                    new UserRef(
                            account.id(),
                            null,
                            null,
                            null,
                            "ACTIVE".equals(account.accountStatus())));
        }
        var person = orgQueryApi.person(account.personId());
        return Optional.of(
                new UserRef(
                        account.id(),
                        account.personId(),
                        person.orgUnitId(),
                        account.restrictedOrgId(),
                        "ACTIVE".equals(account.accountStatus())
                                && "ACTIVE".equals(person.status())));
    }

    private Optional<UserOptionRef> toUserOption(UserOptionAccount account) {
        return Optional.ofNullable(orgQueryApi.person(account.personId()))
                .filter(person -> "ACTIVE".equals(person.status()))
                .map(person -> new UserOptionRef(account.id(), account.username(), person.name()));
    }

    private record AccountRef(
            UUID id, UUID personId, UUID restrictedOrgId, String accountStatus, String userType) {}

    private record UserOptionAccount(UUID id, UUID personId, String username) {}
}

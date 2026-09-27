package com.plant.eam.iam.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.common.web.BizException;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.org.api.OrgQueryApi;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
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

    public IamUserQueryService(JdbcTemplate jdbcTemplate, OrgQueryApi orgQueryApi) {
        this.jdbcTemplate = jdbcTemplate;
        this.orgQueryApi = orgQueryApi;
    }

    @Override
    public Optional<UserRef> user(UUID userId) {
        return jdbcTemplate
                .query(
                        "select id, person_id, restricted_org_id, status from sys.iam_user where id = ?",
                        (rs, rowNum) ->
                                new AccountRef(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("person_id", UUID.class),
                                        rs.getObject("restricted_org_id", UUID.class),
                                        rs.getString("status")),
                        userId)
                .stream()
                .findFirst()
                .flatMap(this::toUserRef);
    }

    @Override
    public Optional<UserRef> userOfPerson(UUID personId) {
        return jdbcTemplate
                .query(
                        "select id, person_id, restricted_org_id, status from sys.iam_user where person_id = ?",
                        (rs, rowNum) ->
                                new AccountRef(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("person_id", UUID.class),
                                        rs.getObject("restricted_org_id", UUID.class),
                                        rs.getString("status")),
                        personId)
                .stream()
                .findFirst()
                .flatMap(this::toUserRef);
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
        return new CurrentUser(
                principal.userId(),
                principal.getUsername(),
                principal.personId(),
                principal.orgUnitId(),
                principal.mustChangePassword(),
                permissions);
    }

    private Optional<UserRef> toUserRef(AccountRef account) {
        return orgQueryApi
                .person(account.personId())
                .map(
                        person ->
                                new UserRef(
                                        account.id(),
                                        account.personId(),
                                        person.orgUnitId(),
                                        account.restrictedOrgId(),
                                        "ACTIVE".equals(account.accountStatus())
                                                && "ACTIVE".equals(person.status())));
    }

    private record AccountRef(UUID id, UUID personId, UUID restrictedOrgId, String accountStatus) {}
}

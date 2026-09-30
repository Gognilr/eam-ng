package com.plant.eam.iam.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.PersonSyncRef;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@DisplayName("共用终端离线凭据按组织范围查询")
class MobileIdentityCredentialScopeTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("先解析终端组织内有效人员和账号，再仅按账号编号读取凭据")
    void readsOnlyCredentialsForPeopleInTerminalOrgTree() {
        UUID root = UUID.fromString("0192c20a-7b7d-7000-8000-000000000021");
        UUID personId = UUID.fromString("0192c20a-7b7d-7000-8000-000000000022");
        UUID userId = UUID.fromString("0192c20a-7b7d-7000-8000-000000000023");
        UUID deviceId = UUID.fromString("0192c20a-7b7d-7000-8000-000000000024");
        UUID unitId = UUID.fromString("0192c20a-7b7d-7000-8000-000000000025");
        OrgQueryApi organizations = mock(OrgQueryApi.class);
        when(organizations.activePersonsInTree(root))
                .thenReturn(List.of(new PersonSyncRef(personId, "E-1", "人员", unitId, "ACTIVE")));
        when(organizations.isUnder(any(UUID.class), eq(root))).thenReturn(true);
        UserQueryApi users = mock(UserQueryApi.class);
        when(users.userOfPerson(personId))
                .thenReturn(Optional.of(new UserRef(userId, personId, unitId, null, true)));
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String scopedCredentialQuery =
                "select qr_token_sha, card_uid_sha, card_uid_salt, pin_hash from sys.iam_user where id = ? and status = 'ACTIVE' and user_type <> 'SYSTEM'";
        doReturn(List.of())
                .when(jdbc)
                .query(eq(scopedCredentialQuery), any(RowMapper.class), eq(userId));

        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken("terminal", null, List.of());
        authentication.setDetails(
                new TerminalContext(
                        deviceId, "T-1", "EX_PAD", "SHARED", root, null, "ACTIVE", "f".repeat(64)));
        SecurityContextHolder.getContext().setAuthentication(authentication);

        MobileIdentityService service = new MobileIdentityService(jdbc, users, organizations);

        assertThat(service.offlineCredentialsForCurrentTerminal()).isEmpty();
        verify(organizations).activePersonsInTree(root);
        verify(users).userOfPerson(personId);
        verify(jdbc).query(eq(scopedCredentialQuery), any(RowMapper.class), eq(userId));
    }
}

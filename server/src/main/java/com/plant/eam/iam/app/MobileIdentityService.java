package com.plant.eam.iam.app;

import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.MobileIdentityApi;
import com.plant.eam.iam.api.MobileIdentityApi.MobileTerminal;
import com.plant.eam.iam.api.MobileIdentityApi.OfflineCredential;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.iam.security.TerminalContextAccess;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.PersonSyncRef;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Provides trusted terminal context and credentials limited to a shared terminal's org subtree. */
@Service
@Transactional(readOnly = true)
public class MobileIdentityService implements MobileIdentityApi {

    private final JdbcTemplate jdbc;
    private final UserQueryApi users;
    private final OrgQueryApi organizations;

    public MobileIdentityService(JdbcTemplate jdbc, UserQueryApi users, OrgQueryApi organizations) {
        this.jdbc = jdbc;
        this.users = users;
        this.organizations = organizations;
    }

    @Override
    public MobileTerminal currentTerminal() {
        TerminalContext terminal = TerminalContextAccess.current();
        return new MobileTerminal(
                terminal.deviceId(),
                terminal.deviceNo(),
                terminal.deviceKind(),
                terminal.mode(),
                terminal.ownerOrgId(),
                terminal.ownerUserId(),
                terminal.status());
    }

    @Override
    public boolean currentUserWithinTerminalScope() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !(authentication.getPrincipal() instanceof UserPrincipal principal)) {
            return false;
        }
        TerminalContext terminal;
        try {
            terminal = TerminalContextAccess.current();
        } catch (RuntimeException exception) {
            return false;
        }
        UserRef user = users.user(principal.userId()).filter(UserRef::active).orElse(null);
        if (user == null) return false;
        if ("SHARED".equals(terminal.mode())) {
            return terminal.ownerOrgId() != null
                    && user.orgUnitId() != null
                    && organizations.isUnder(user.orgUnitId(), terminal.ownerOrgId());
        }
        return "PERSONAL".equals(terminal.mode())
                && terminal.ownerUserId() != null
                && terminal.ownerUserId().equals(principal.userId());
    }

    @Override
    public List<OfflineCredential> offlineCredentialsForCurrentTerminal() {
        TerminalContext terminal = TerminalContextAccess.current();
        if (!"SHARED".equals(terminal.mode()) || terminal.ownerOrgId() == null) {
            return List.of();
        }
        return organizations.activePersonsInTree(terminal.ownerOrgId()).stream()
                .filter(person -> "ACTIVE".equals(person.status()))
                .filter(
                        person ->
                                person.orgUnitId() != null
                                        && organizations.isUnder(
                                                person.orgUnitId(), terminal.ownerOrgId()))
                .map(
                        person ->
                                users.userOfPerson(person.id())
                                        .filter(
                                                user ->
                                                        user.active()
                                                                && person.id()
                                                                        .equals(user.personId())
                                                                && person.orgUnitId()
                                                                        .equals(user.orgUnitId()))
                                        .flatMap(user -> credentialFor(user.id(), person)))
                .flatMap(java.util.Optional::stream)
                .toList();
    }

    @Override
    @Transactional
    public void recordSyncForCurrentTerminal(String appVersion, OffsetDateTime syncedAt) {
        TerminalContext terminal = TerminalContextAccess.current();
        int updated =
                jdbc.update(
                        "update sys.iam_device set last_sync_at = ?, app_version = ?, updated_at = ?, version = version + 1 where id = ? and status = 'ACTIVE'",
                        syncedAt,
                        appVersion,
                        syncedAt,
                        terminal.deviceId());
        if (updated != 1) {
            throw new com.plant.eam.common.api.BizException(
                    com.plant.eam.iam.domain.IamErrors.DEVICE_STATE_CONFLICT);
        }
    }

    private java.util.Optional<OfflineCredential> credentialFor(UUID userId, PersonSyncRef person) {
        return jdbc
                .query(
                        "select qr_token_sha, card_uid_sha, card_uid_salt, pin_hash from sys.iam_user where id = ? and status = 'ACTIVE' and user_type <> 'SYSTEM'",
                        (rs, rowNum) ->
                                new OfflineCredential(
                                        userId,
                                        person.name(),
                                        person.employeeNo(),
                                        rs.getString("qr_token_sha"),
                                        rs.getString("card_uid_sha"),
                                        rs.getString("card_uid_salt"),
                                        rs.getString("pin_hash")),
                        userId)
                .stream()
                .findFirst();
    }
}

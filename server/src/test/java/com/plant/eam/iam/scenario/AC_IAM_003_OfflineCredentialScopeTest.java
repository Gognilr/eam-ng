package com.plant.eam.iam.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.iam.api.MobileIdentityApi;
import com.plant.eam.iam.api.MobileIdentityApi.OfflineCredential;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@DemoIntegrationTest
@DisplayName("AC-IAM-003 服务端离线凭据只包含终端组织范围内的有效人员")
class AC_IAM_003_OfflineCredentialScopeTest extends PostgresTestSupport {

    @Autowired private JdbcTemplate jdbc;

    @Autowired private MobileIdentityApi mobileIdentity;

    @Autowired private Clock clock;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("共用终端离线凭据包含本级和下级有效账号，排除范围外、离职及停用账号")
    void returnsOnlyActiveAccountsForActivePeopleInTerminalOrgTree() {
        String typeCode = "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbc.update(
                "insert into sys.org_type (id, code, name) values (?, ?, ?)",
                UUID.randomUUID(),
                typeCode,
                typeCode);
        UUID root = insertUnit(null, null, 1, typeCode);
        UUID child = insertUnit(root, "/" + root + "/", 2, typeCode);
        UUID outside = insertUnit(null, null, 1, typeCode);
        UUID rootPerson = insertPerson(root, "ACTIVE");
        UUID childPerson = insertPerson(child, "ACTIVE");
        UUID outsidePerson = insertPerson(outside, "ACTIVE");
        UUID leftPerson = insertPerson(child, "LEFT");
        UUID disabledAccountPerson = insertPerson(child, "ACTIVE");
        UUID rootUser = insertUser(rootPerson, "ACTIVE", "1");
        UUID childUser = insertUser(childPerson, "ACTIVE", "2");
        insertUser(outsidePerson, "ACTIVE", "3");
        insertUser(leftPerson, "ACTIVE", "4");
        insertUser(disabledAccountPerson, "DISABLED", "5");

        UUID deviceId = UUID.randomUUID();
        String deviceNo = "TERM-" + deviceId.toString().substring(0, 8);
        TerminalContext terminal =
                new TerminalContext(
                        deviceId,
                        deviceNo,
                        "EX_PAD",
                        "SHARED",
                        root,
                        null,
                        "ACTIVE",
                        "f".repeat(64));
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken("terminal", null, List.of());
        authentication.setDetails(terminal);
        SecurityContextHolder.getContext().setAuthentication(authentication);

        List<OfflineCredential> credentials = mobileIdentity.offlineCredentialsForCurrentTerminal();

        assertThat(credentials)
                .extracting(OfflineCredential::userId)
                .containsExactlyInAnyOrder(rootUser, childUser);
        assertThat(credentials)
                .filteredOn(credential -> credential.userId().equals(rootUser))
                .singleElement()
                .satisfies(
                        credential -> {
                            assertThat(credential.name()).isEqualTo(employeeNo(rootPerson));
                            assertThat(credential.employeeNo()).startsWith("E");
                            assertThat(credential.qrHash()).isEqualTo("1".repeat(64));
                            assertThat(credential.cardHash()).isEqualTo("a".repeat(64));
                            assertThat(credential.cardSalt()).isEqualTo("b".repeat(32));
                            assertThat(credential.pinHash())
                                    .isEqualTo("pin-hash-" + employeeNo(rootPerson));
                        });
    }

    private UUID insertUnit(UUID parent, String parentPath, int depth, String typeCode) {
        UUID id = UUID.randomUUID();
        String path = parentPath == null ? "/" + id + "/" : parentPath + id + "/";
        String unitCode = "U" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbc.update(
                "insert into sys.org_unit (id, parent_id, path, depth, code, name, type_code, status) values (?, ?, ?, ?, ?, ?, ?, 'ACTIVE')",
                id,
                parent,
                path,
                depth,
                unitCode,
                unitCode,
                typeCode);
        return id;
    }

    private UUID insertPerson(UUID unitId, String status) {
        UUID id = UUID.randomUUID();
        String employeeNo = employeeNo(id);
        jdbc.update(
                "insert into sys.org_person (id, emp_no, name, person_type, org_unit_id, status, left_date) values (?, ?, ?, 'EMPLOYEE', ?, ?, case when ? = 'LEFT' then current_date else null end)",
                id,
                employeeNo,
                employeeNo,
                unitId,
                status,
                status);
        return id;
    }

    private UUID insertUser(UUID personId, String status, String digestPrefix) {
        UUID userId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(clock);
        String number = employeeNo(personId);
        jdbc.update(
                "insert into sys.iam_user (id, created_at, updated_at, version, username, person_id, user_type, status, password_hash, password_changed_at, must_change_password, failed_count, pin_hash, qr_token_sha, card_uid_sha, card_uid_salt) values (?, ?, ?, 0, ?, ?, 'INTERNAL', ?, 'password-placeholder', ?, false, 0, ?, ?, ?, ?)",
                userId,
                now,
                now,
                "user-" + number,
                personId,
                status,
                now,
                "pin-hash-" + number,
                digestPrefix.repeat(64),
                "a".repeat(64),
                "b".repeat(32));
        return userId;
    }

    private static String employeeNo(UUID personId) {
        return "E" + personId.toString().replace("-", "").substring(0, 12);
    }
}

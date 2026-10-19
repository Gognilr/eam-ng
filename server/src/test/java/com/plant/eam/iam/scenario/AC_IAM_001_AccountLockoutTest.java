package com.plant.eam.iam.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.config.api.ParamApi;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

@DemoIntegrationTest
@DisplayName("AC-IAM-001 连续登录失败锁定、管理员解锁后恢复登录")
class AC_IAM_001_AccountLockoutTest extends PostgresTestSupport {

    private static final String TEST_IP = "192.0.2.80";
    private static final String TEST_AGENT = "AC-IAM-001 integration test";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private Clock clock;
    @Autowired private ParamApi paramApi;

    @Test
    @DisplayName("达到配置的失败次数后锁定，锁定期拒绝正确口令，只有有权管理员能解锁")
    void accountLocksAndAnAuthorizedAdministratorCanUnlockIt() throws Exception {
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.auth_permission where code = 'sys:user:edit' and deprecated = false",
                                Integer.class))
                .isEqualTo(1);
        TestUsers users = createTemporaryUsers();
        int maximumFailures = paramApi.requiredInteger("iam.login.max-fails");
        int lockMinutes = paramApi.requiredInteger("iam.login.lock-minutes");
        String incorrectPassword = UUID.randomUUID().toString();

        for (int attempt = 1; attempt < maximumFailures; attempt++) {
            login(users.target().username(), incorrectPassword)
                    .andExpect(status().isUnauthorized());
        }
        assertAccount(users.target().id(), "ACTIVE", maximumFailures - 1, null);

        login(users.target().username(), incorrectPassword).andExpect(status().isUnauthorized());

        AccountState locked = account(users.target().id());
        assertThat(locked.status()).isEqualTo("LOCKED");
        assertThat(locked.failedCount()).isEqualTo(maximumFailures);
        OffsetDateTime now = OffsetDateTime.now(clock);
        assertThat(locked.lockedUntil()).isAfter(now);
        assertThat(Duration.between(now, locked.lockedUntil()).toMinutes())
                .isLessThanOrEqualTo(lockMinutes);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.iam_login_log where user_id = ? and result = 'LOCKED'",
                                Integer.class,
                                users.target().id()))
                .isEqualTo(1);

        login(users.target().username(), users.target().password())
                .andExpect(status().isUnauthorized());
        assertAccount(users.target().id(), "LOCKED", maximumFailures, locked.lockedUntil());

        MockHttpSession observerSession = authenticatedSession(users.observer());
        mockMvc.perform(
                        post("/api/v1/iam/users/{id}/actions/unlock", users.target().id())
                                .session(observerSession)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of("version", locked.version()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("COMMON-403"));
        assertAccount(users.target().id(), "LOCKED", maximumFailures, locked.lockedUntil());

        MockHttpSession adminSession = authenticatedSession(users.admin());
        mockMvc.perform(
                        post("/api/v1/iam/users/{id}/actions/unlock", users.target().id())
                                .session(adminSession)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of("version", locked.version()))))
                .andExpect(status().isNoContent());

        assertAccount(users.target().id(), "ACTIVE", 0, null);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.aud_log where action = 'iam.user.unlock' and doc_id = ?",
                                Integer.class,
                                users.target().id()))
                .isEqualTo(1);

        MvcResult successfulLogin =
                login(users.target().username(), users.target().password())
                        .andExpect(status().isOk())
                        .andReturn();
        assertThat(successfulLogin.getResponse().getContentAsString())
                .contains("\"mustChangePassword\":false");
        MockHttpSession targetSession =
                (MockHttpSession) successfulLogin.getRequest().getSession(false);
        int sessionIdleMinutes = paramApi.requiredInteger("iam.session.idle-minutes");
        assertThat(targetSession.getMaxInactiveInterval()).isEqualTo(sessionIdleMinutes * 60);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select last_login_ip from sys.iam_user where id = ?",
                                String.class,
                                users.target().id()))
                .isEqualTo(TEST_IP);
        mockMvc.perform(post("/api/v1/iam/auth/logout").session(targetSession).with(csrf()))
                .andExpect(status().isNoContent());

        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.iam_login_log where user_id = ? and login_type = 'PASSWORD' and ip = ? and user_agent = ?",
                                Integer.class,
                                users.target().id(),
                                TEST_IP,
                                TEST_AGENT))
                .isEqualTo(maximumFailures + 2);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.iam_login_log where user_id = ? and login_type = 'LOGOUT' and channel = 'WEB' and result = 'SUCCESS'",
                                Integer.class,
                                users.target().id()))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-IAM-001 锁定期满后账号自动恢复，失败计数从零重新开始")
    void expiredLockStartsANewFailureSequence() throws Exception {
        TestUsers users = createTemporaryUsers();
        int maximumFailures = paramApi.requiredInteger("iam.login.max-fails");
        String incorrectPassword = UUID.randomUUID().toString();
        for (int attempt = 0; attempt < maximumFailures; attempt++) {
            login(users.target().username(), incorrectPassword)
                    .andExpect(status().isUnauthorized());
        }
        assertThat(account(users.target().id()).status()).isEqualTo("LOCKED");
        jdbcTemplate.update(
                "update sys.iam_user set locked_until = ? where id = ?",
                OffsetDateTime.now(clock).minusSeconds(1),
                users.target().id());

        login(users.target().username(), incorrectPassword).andExpect(status().isUnauthorized());

        assertAccount(users.target().id(), "ACTIVE", 1, null);
    }

    @Test
    @DisplayName("首次登录必须先改口令，修改后才可访问需登录的模块")
    void firstLoginMustChangePasswordBeforeUsingProtectedModules() throws Exception {
        TestUsers users = createTemporaryUsers();
        jdbcTemplate.update(
                "update sys.iam_user set must_change_password = true, password_changed_at = null where id = ?",
                users.target().id());

        MvcResult login =
                login(users.target().username(), users.target().password())
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.mustChangePassword").value(true))
                        .andReturn();
        MockHttpSession session = (MockHttpSession) login.getRequest().getSession(false);
        mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                        "/api/v1/approval/todo")
                                .session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("COMMON-403"));

        String replacementPassword = temporaryPassword();
        mockMvc.perform(
                        post("/api/v1/iam/auth/change-password")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "currentPassword",
                                                        users.target().password(),
                                                        "newPassword",
                                                        replacementPassword))))
                .andExpect(status().isNoContent());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select must_change_password from sys.iam_user where id = ?",
                                Boolean.class,
                                users.target().id()))
                .isFalse();
        mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                        "/api/v1/approval/todo")
                                .session(session))
                .andExpect(status().isOk());

        mockMvc.perform(
                        post("/api/v1/iam/auth/change-password")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "currentPassword",
                                                        replacementPassword,
                                                        "newPassword",
                                                        users.target().password()))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IAM-005"));
    }

    private ResultActions login(String username, String password) throws Exception {
        return mockMvc.perform(
                post("/api/v1/iam/auth/login")
                        .with(csrf())
                        .with(
                                request -> {
                                    request.setRemoteAddr(TEST_IP);
                                    return request;
                                })
                        .header("User-Agent", TEST_AGENT)
                        .contentType("application/json")
                        .content(
                                objectMapper.writeValueAsString(
                                        Map.of("username", username, "password", password))));
    }

    private MockHttpSession authenticatedSession(TemporaryUser user) throws Exception {
        MvcResult result =
                login(user.username(), user.password()).andExpect(status().isOk()).andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private TestUsers createTemporaryUsers() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String typeCode = "IAM_" + suffix;
        UUID orgId = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into sys.org_type (code, name, sort, enabled) values (?, ?, 0, true)",
                typeCode,
                typeCode);
        jdbcTemplate.update(
                "insert into sys.org_unit (id, parent_id, path, depth, code, name, type_code, sort, status, created_at, updated_at, version) values (?, null, ?, 1, ?, ?, ?, 0, 'ACTIVE', ?, ?, 0)",
                orgId,
                "/" + orgId + "/",
                "UNIT_" + suffix,
                "UNIT_" + suffix,
                typeCode,
                OffsetDateTime.now(clock),
                OffsetDateTime.now(clock));

        TemporaryUser target = createUser("target", suffix, orgId, temporaryPassword());
        TemporaryUser observer = createUser("observer", suffix, orgId, temporaryPassword());
        TemporaryUser admin = createUser("admin", suffix, orgId, temporaryPassword());
        UUID roleId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.auth_role (id, created_at, updated_at, version, code, name, builtin, enabled) values (?, ?, ?, 0, ?, ?, false, true)",
                roleId,
                now,
                now,
                "IAM_TEST_" + suffix,
                "IAM 测试管理员 " + suffix);
        jdbcTemplate.update(
                "insert into sys.auth_role_permission (role_id, permission_code) values (?, 'sys:user:edit')",
                roleId);
        jdbcTemplate.update(
                "insert into sys.auth_user_role (id, created_at, updated_at, version, user_id, role_id, valid_from, reason) values (?, ?, ?, 0, ?, ?, ?, ?)",
                UUID.randomUUID(),
                now,
                now,
                admin.id(),
                roleId,
                LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai")),
                "AC-IAM-001 临时自动化测试授权");
        return new TestUsers(target, observer, admin);
    }

    private static String temporaryPassword() {
        return "Temp-" + UUID.randomUUID() + "a1!";
    }

    private TemporaryUser createUser(String role, String suffix, UUID orgId, String password) {
        UUID personId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        String username = "iam-" + role + "-" + suffix;
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.org_person (id, emp_no, name, person_type, org_unit_id, status, created_at, updated_at, version) values (?, ?, ?, 'EMPLOYEE', ?, 'ACTIVE', ?, ?, 0)",
                personId,
                "EMP_" + role + "_" + suffix,
                "自动化临时人员 " + role,
                orgId,
                now,
                now);
        jdbcTemplate.update(
                "insert into sys.iam_user (id, username, person_id, user_type, status, password_hash, password_changed_at, must_change_password, failed_count, created_at, updated_at, version) values (?, ?, ?, 'INTERNAL', 'ACTIVE', ?, ?, false, 0, ?, ?, 0)",
                userId,
                username,
                personId,
                passwordEncoder.encode(password),
                now,
                now,
                now);
        return new TemporaryUser(userId, username, password);
    }

    private void assertAccount(
            UUID id, String status, int failedCount, OffsetDateTime lockedUntil) {
        AccountState actual = account(id);
        assertThat(actual.status()).isEqualTo(status);
        assertThat(actual.failedCount()).isEqualTo(failedCount);
        assertThat(actual.lockedUntil()).isEqualTo(lockedUntil);
    }

    private AccountState account(UUID id) {
        return jdbcTemplate.queryForObject(
                "select status, failed_count, locked_until, version from sys.iam_user where id = ?",
                (rs, rowNum) ->
                        new AccountState(
                                rs.getString("status"),
                                rs.getInt("failed_count"),
                                rs.getObject("locked_until", OffsetDateTime.class),
                                rs.getInt("version")),
                id);
    }

    private record TemporaryUser(UUID id, String username, String password) {}

    private record TestUsers(TemporaryUser target, TemporaryUser observer, TemporaryUser admin) {}

    private record AccountState(
            String status, int failedCount, OffsetDateTime lockedUntil, int version) {}
}

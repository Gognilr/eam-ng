package com.plant.eam.iam.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

@DemoIntegrationTest
@DisplayName("AC-IAM-007 Web 登录按规范化账号实施请求限流")
class AC_IAM_007_LoginRateLimitTest extends PostgresTestSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private Clock clock;

    private String previousMaximum;
    private String previousWindow;

    @BeforeEach
    void configureShortLimitForScenario() {
        previousMaximum = parameterValue("iam.login.rate-limit.max-requests");
        previousWindow = parameterValue("iam.login.rate-limit.window-seconds");
        assertThat(
                        jdbcTemplate.update(
                                "update sys.cfg_param set value = '2' where code = 'iam.login.rate-limit.max-requests'"))
                .isEqualTo(1);
        assertThat(
                        jdbcTemplate.update(
                                "update sys.cfg_param set value = '60' where code = 'iam.login.rate-limit.window-seconds'"))
                .isEqualTo(1);
    }

    @AfterEach
    void restoreDefaultLimits() {
        jdbcTemplate.update(
                "update sys.cfg_param set value = ? where code = 'iam.login.rate-limit.max-requests'",
                previousMaximum);
        jdbcTemplate.update(
                "update sys.cfg_param set value = ? where code = 'iam.login.rate-limit.window-seconds'",
                previousWindow);
    }

    @Test
    @DisplayName("成功与失败尝试共用账号窗口，伪造转发头不能绕过 429")
    void limitsAllPasswordAttemptsByNormalizedUsername() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String username = "iam-limit-" + suffix;
        String password = "Temp-" + UUID.randomUUID() + "a1!";
        UUID orgId = UUID.randomUUID();
        UUID personId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(clock);
        String orgType = "IAM_LIMIT_" + suffix;

        jdbcTemplate.update(
                "insert into sys.org_type (code, name, sort, enabled) values (?, ?, 0, true)",
                orgType,
                orgType);
        jdbcTemplate.update(
                "insert into sys.org_unit (id, parent_id, path, depth, code, name, type_code, sort, status, created_at, updated_at, version) values (?, null, ?, 1, ?, ?, ?, 0, 'ACTIVE', ?, ?, 0)",
                orgId,
                "/" + orgId + "/",
                "UNIT_" + suffix,
                "UNIT_" + suffix,
                orgType,
                now,
                now);
        jdbcTemplate.update(
                "insert into sys.org_person (id, emp_no, name, person_type, org_unit_id, status, created_at, updated_at, version) values (?, ?, ?, 'EMPLOYEE', ?, 'ACTIVE', ?, ?, 0)",
                personId,
                "EMP_" + suffix,
                "登录限流自动化临时人员",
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

        login(username, "incorrect-password", "192.0.2.80", "203.0.113.10")
                .andExpect(status().isUnauthorized());
        login(username, password, "192.0.2.81", "203.0.113.11").andExpect(status().isOk());
        MvcResult limited =
                login(
                                username.toUpperCase(java.util.Locale.ROOT),
                                password,
                                "192.0.2.82",
                                "203.0.113.12")
                        .andExpect(status().isTooManyRequests())
                        .andExpect(jsonPath("$.code").value("COMMON-429"))
                        .andExpect(header().exists("Retry-After"))
                        .andReturn();
        assertThat(Integer.parseInt(limited.getResponse().getHeader("Retry-After")))
                .isBetween(1, 60);

        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.iam_login_log where username = ? and login_type = 'PASSWORD' and result = 'RATE_LIMITED'",
                                Integer.class,
                                username.toUpperCase(java.util.Locale.ROOT)))
                .isEqualTo(1);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select failed_count from sys.iam_user where id = ?",
                                Integer.class,
                                userId))
                .isZero();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.iam_login_log where username = ? and login_type = 'PASSWORD' and ip in ('203.0.113.10', '203.0.113.11', '203.0.113.12')",
                                Integer.class,
                                username))
                .isZero();
    }

    private ResultActions login(
            String username, String password, String remoteAddress, String forwardedAddress)
            throws Exception {
        return mockMvc.perform(
                post("/api/v1/iam/auth/login")
                        .with(csrf())
                        .with(
                                request -> {
                                    request.setRemoteAddr(remoteAddress);
                                    return request;
                                })
                        .header("Forwarded", "for=" + forwardedAddress)
                        .header("X-Forwarded-For", forwardedAddress)
                        .contentType("application/json")
                        .content(
                                objectMapper.writeValueAsString(
                                        Map.of("username", username, "password", password))));
    }

    private String parameterValue(String code) {
        return jdbcTemplate.queryForObject(
                "select value from sys.cfg_param where code = ?", String.class, code);
    }
}

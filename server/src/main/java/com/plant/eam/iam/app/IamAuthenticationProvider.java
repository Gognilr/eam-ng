package com.plant.eam.iam.app;

import com.plant.eam.common.api.TooManyRequestsException;
import com.plant.eam.common.security.AuthorityProvider;
import com.plant.eam.common.security.AuthorizationSnapshot;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCallback;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class IamAuthenticationProvider implements AuthenticationProvider {

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final AuthorityProvider authorityProvider;
    private final UserQueryApi userQueryApi;
    private final ParamApi paramApi;
    private final Clock clock;

    public IamAuthenticationProvider(
            JdbcTemplate jdbcTemplate,
            PasswordEncoder passwordEncoder,
            AuthorityProvider authorityProvider,
            UserQueryApi userQueryApi,
            ParamApi paramApi,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.authorityProvider = authorityProvider;
        this.userQueryApi = userQueryApi;
        this.paramApi = paramApi;
        this.clock = clock;
    }

    @Override
    @Transactional(noRollbackFor = {AuthenticationException.class, TooManyRequestsException.class})
    public Authentication authenticate(Authentication authentication)
            throws AuthenticationException {
        String username = authentication.getName();
        String rawPassword = String.valueOf(authentication.getCredentials());
        LoginRequestDetails requestDetails = requestDetails(authentication);
        checkLoginRateLimit(username, requestDetails);
        List<Account> matches =
                jdbcTemplate.query(
                        "select id, person_id, username, status, password_hash, failed_count, locked_until, must_change_password, password_changed_at from sys.iam_user where username = ? for update",
                        (rs, rowNum) ->
                                new Account(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("person_id", UUID.class),
                                        rs.getString("username"),
                                        rs.getString("status"),
                                        rs.getString("password_hash"),
                                        rs.getInt("failed_count"),
                                        rs.getObject("locked_until", OffsetDateTime.class),
                                        rs.getBoolean("must_change_password"),
                                        rs.getObject("password_changed_at", OffsetDateTime.class)),
                        username);
        if (matches.isEmpty()) {
            logLogin(null, username, "BAD_CREDENTIAL", requestDetails);
            throw new BadCredentialsException("账号或口令不正确");
        }
        Account account = matches.getFirst();
        OffsetDateTime now = OffsetDateTime.now(clock);
        int expiryDays = paramApi.requiredInteger("iam.password.expire-days");
        boolean passwordExpired =
                account.passwordChangedAt() == null
                        || (expiryDays > 0
                                && !account.passwordChangedAt().plusDays(expiryDays).isAfter(now));
        if ("LOCKED".equals(account.status())
                && account.lockedUntil() != null
                && account.lockedUntil().isAfter(now)) {
            logLogin(account.id(), username, "LOCKED", requestDetails);
            throw new LockedException("账号当前处于锁定状态");
        }
        if ("LOCKED".equals(account.status())) {
            jdbcTemplate.update(
                    "update sys.iam_user set status = 'ACTIVE', failed_count = 0, locked_until = null, updated_at = ?, version = version + 1 where id = ?",
                    now,
                    account.id());
            account = account.afterTimedUnlock();
        }
        if ("DISABLED".equals(account.status())) {
            logLogin(account.id(), username, "DISABLED", requestDetails);
            throw new DisabledException("账号已停用");
        }
        UserRef user = userQueryApi.user(account.id()).orElse(null);
        if (user == null || !user.active()) {
            logLogin(account.id(), username, "DISABLED", requestDetails);
            throw new DisabledException("账号或人员已停用");
        }
        if (account.passwordHash() == null
                || !passwordEncoder.matches(rawPassword, account.passwordHash())) {
            recordFailure(account, now, requestDetails);
            throw new BadCredentialsException("账号或口令不正确");
        }

        jdbcTemplate.update(
                "update sys.iam_user set failed_count = 0, locked_until = null, status = 'ACTIVE', last_login_at = ?, last_login_ip = ?, updated_at = ?, version = version + 1 where id = ?",
                now,
                requestDetails.remoteAddress(),
                now,
                account.id());
        logLogin(account.id(), username, "SUCCESS", requestDetails);
        AuthorizationSnapshot authorization = authorityProvider.snapshot(account.id());
        UserPrincipal principal =
                new UserPrincipal(
                        account.id(),
                        user.personId(),
                        user.orgUnitId(),
                        account.username(),
                        account.mustChangePassword() || passwordExpired,
                        authorization.version(),
                        authorization.permissions());
        return UsernamePasswordAuthenticationToken.authenticated(
                principal,
                null,
                principal.getAuthorities().stream()
                        .map(authority -> new SimpleGrantedAuthority(authority.getAuthority()))
                        .toList());
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
    }

    private void recordFailure(
            Account account, OffsetDateTime now, LoginRequestDetails requestDetails) {
        int maxFails = paramApi.requiredInteger("iam.login.max-fails");
        int lockMinutes = paramApi.requiredInteger("iam.login.lock-minutes");
        int failedCount = account.failedCount() + 1;
        if (failedCount >= maxFails) {
            jdbcTemplate.update(
                    "update sys.iam_user set failed_count = ?, status = 'LOCKED', locked_until = ?, updated_at = ?, version = version + 1 where id = ?",
                    failedCount,
                    now.plusMinutes(lockMinutes),
                    now,
                    account.id());
            logLogin(account.id(), account.username(), "LOCKED", requestDetails);
            throw new LockedException("连续登录失败次数过多，账号已锁定");
        }
        jdbcTemplate.update(
                "update sys.iam_user set failed_count = ?, updated_at = ?, version = version + 1 where id = ?",
                failedCount,
                now,
                account.id());
        logLogin(account.id(), account.username(), "BAD_CREDENTIAL", requestDetails);
    }

    private void checkLoginRateLimit(String username, LoginRequestDetails requestDetails) {
        if (!"WEB".equals(requestDetails.channel())) return;
        int maximumRequests = paramApi.requiredInteger("iam.login.rate-limit.max-requests");
        int windowSeconds = paramApi.requiredInteger("iam.login.rate-limit.window-seconds");
        if (maximumRequests < 1 || windowSeconds < 1) {
            throw new IllegalStateException("Web 登录限流参数必须为正整数");
        }

        String normalizedUsername = username.toLowerCase(Locale.ROOT);
        jdbcTemplate.execute(
                "select pg_advisory_xact_lock(hashtextextended(?, 0))",
                (PreparedStatementCallback<Void>)
                        statement -> {
                            statement.setString(1, normalizedUsername);
                            statement.execute();
                            return null;
                        });

        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime windowStart = now.minusSeconds(windowSeconds);
        int attemptCount =
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.iam_login_log where lower(username) = ? and login_type = 'PASSWORD' and channel = 'WEB' and result <> 'RATE_LIMITED' and logged_at >= ?",
                        Integer.class,
                        normalizedUsername,
                        windowStart);
        if (attemptCount < maximumRequests) {
            return;
        }

        OffsetDateTime oldestAttempt =
                jdbcTemplate.queryForObject(
                        "select min(logged_at) from sys.iam_login_log where lower(username) = ? and login_type = 'PASSWORD' and channel = 'WEB' and result <> 'RATE_LIMITED' and logged_at >= ?",
                        OffsetDateTime.class,
                        normalizedUsername,
                        windowStart);
        OffsetDateTime retryAt = oldestAttempt.plusSeconds(windowSeconds);
        long retryAfterMillis = Math.max(0, Duration.between(now, retryAt).toMillis());
        long retryAfterSeconds = Math.max(1, (retryAfterMillis + 999) / 1000);
        logLogin(null, username, "RATE_LIMITED", requestDetails);
        throw new TooManyRequestsException(retryAfterSeconds);
    }

    private void logLogin(
            UUID userId, String username, String result, LoginRequestDetails requestDetails) {
        jdbcTemplate.update(
                "insert into sys.iam_login_log (user_id, username, login_type, channel, device_id, ip, user_agent, result, logged_at) values (?, ?, 'PASSWORD', ?, ?, ?, ?, ?, ?)",
                userId,
                username,
                requestDetails.channel(),
                requestDetails.deviceId(),
                requestDetails.remoteAddress(),
                IamLoginLog.truncateUserAgent(requestDetails.userAgent()),
                result,
                OffsetDateTime.now(clock));
    }

    private static LoginRequestDetails requestDetails(Authentication authentication) {
        return authentication.getDetails() instanceof LoginRequestDetails details
                ? details
                : new LoginRequestDetails(null, null);
    }

    private record Account(
            UUID id,
            UUID personId,
            String username,
            String status,
            String passwordHash,
            int failedCount,
            OffsetDateTime lockedUntil,
            boolean mustChangePassword,
            OffsetDateTime passwordChangedAt) {

        Account afterTimedUnlock() {
            return new Account(
                    id,
                    personId,
                    username,
                    "ACTIVE",
                    passwordHash,
                    0,
                    null,
                    mustChangePassword,
                    passwordChangedAt);
        }
    }
}

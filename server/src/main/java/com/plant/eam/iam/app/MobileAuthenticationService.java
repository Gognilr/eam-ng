package com.plant.eam.iam.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.iam.domain.IamErrors;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.org.api.OrgQueryApi;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MobileAuthenticationService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final AuthenticationManager authenticationManager;
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final SensitiveFieldApi sensitiveFields;
    private final UserQueryApi users;
    private final OrgQueryApi organizations;
    private final ParamApi parameters;
    private final Clock clock;
    private final com.plant.eam.common.Ids ids;

    public MobileAuthenticationService(
            AuthenticationManager authenticationManager,
            JdbcTemplate jdbc,
            PasswordEncoder passwordEncoder,
            SensitiveFieldApi sensitiveFields,
            UserQueryApi users,
            OrgQueryApi organizations,
            ParamApi parameters,
            Clock clock,
            com.plant.eam.common.Ids ids) {
        this.authenticationManager = authenticationManager;
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.sensitiveFields = sensitiveFields;
        this.users = users;
        this.organizations = organizations;
        this.parameters = parameters;
        this.clock = clock;
        this.ids = ids;
    }

    @Transactional(noRollbackFor = BizException.class)
    public TokenPair passwordLogin(
            TerminalContext terminal,
            String username,
            String password,
            String remoteAddress,
            String userAgent) {
        requirePersonal(terminal);
        UsernamePasswordAuthenticationToken attempt =
                UsernamePasswordAuthenticationToken.unauthenticated(username, password);
        attempt.setDetails(
                new LoginRequestDetails(remoteAddress, userAgent, "APP", terminal.deviceId()));
        Authentication result = authenticationManager.authenticate(attempt);
        if (!(result.getPrincipal() instanceof UserPrincipal principal)
                || terminal.ownerUserId() == null
                || !terminal.ownerUserId().equals(principal.userId())
                || isSystemAccount(principal.userId())) {
            throw new BizException(IamErrors.QUICK_LOGIN_REJECTED);
        }
        return issue(terminal, principal.userId(), "PASSWORD", false);
    }

    @Transactional(noRollbackFor = BizException.class)
    public TokenPair quickLogin(
            TerminalContext terminal,
            String credentialType,
            String credential,
            String pin,
            String remoteAddress,
            String userAgent) {
        requireShared(terminal);
        if (credential == null || credential.isBlank() || pin == null)
            throw new BizException(IamErrors.QUICK_LOGIN_REJECTED);
        String loginType;
        String credentialHash;
        if ("QR".equals(credentialType)) {
            loginType = "QR_PIN";
            if (!QrTokenPayload.isCanonical(credential)) {
                logLogin(
                        null,
                        "QR",
                        loginType,
                        "BAD_CREDENTIAL",
                        terminal,
                        remoteAddress,
                        userAgent);
                throw new BizException(IamErrors.QUICK_LOGIN_REJECTED);
            }
            credentialHash = protectedHash(credential);
        } else if ("CARD".equals(credentialType)) {
            loginType = "CARD_PIN";
            credentialHash = protectedHash(MobileOfflineCardHasher.canonicalUid(credential));
        } else {
            throw new BizException(IamErrors.QUICK_LOGIN_REJECTED);
        }

        List<Account> matches =
                jdbc.query(
                        "QR_PIN".equals(loginType)
                                ? "select id, person_id, username, user_type, status, pin_hash, pin_failed_count, pin_locked_until from sys.iam_user where qr_token_hmac = ? for update"
                                : "select id, person_id, username, user_type, status, pin_hash, pin_failed_count, pin_locked_until from sys.iam_user where card_uid_hmac = ? for update",
                        (rs, n) ->
                                new Account(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("person_id", UUID.class),
                                        rs.getString("username"),
                                        rs.getString("user_type"),
                                        rs.getString("status"),
                                        rs.getString("pin_hash"),
                                        rs.getInt("pin_failed_count"),
                                        rs.getObject("pin_locked_until", OffsetDateTime.class)),
                        credentialHash);
        if (matches.size() != 1) {
            logLogin(
                    null,
                    credentialType,
                    loginType,
                    "BAD_CREDENTIAL",
                    terminal,
                    remoteAddress,
                    userAgent);
            throw new BizException(IamErrors.QUICK_LOGIN_REJECTED);
        }

        Account account = matches.getFirst();
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (!"ACTIVE".equals(account.status())
                || "SYSTEM".equals(account.userType())
                || users.user(account.id()).filter(UserRef::active).isEmpty()
                || !withinTerminalScope(terminal, account.personId())) {
            logLogin(
                    account.id(),
                    account.username(),
                    loginType,
                    "DISABLED",
                    terminal,
                    remoteAddress,
                    userAgent);
            throw new BizException(IamErrors.QUICK_LOGIN_REJECTED);
        }
        if (account.pinLockedUntil() != null && account.pinLockedUntil().isAfter(now)) {
            logLogin(
                    account.id(),
                    account.username(),
                    loginType,
                    "PIN_LOCKED",
                    terminal,
                    remoteAddress,
                    userAgent);
            throw new BizException(IamErrors.QUICK_LOGIN_REJECTED);
        }
        if (account.pinHash() == null
                || !validPinFormat(pin)
                || !passwordEncoder.matches(pin, account.pinHash())) {
            recordPinFailure(account, now);
            logLogin(
                    account.id(),
                    account.username(),
                    loginType,
                    "BAD_CREDENTIAL",
                    terminal,
                    remoteAddress,
                    userAgent);
            throw new BizException(IamErrors.QUICK_LOGIN_REJECTED);
        }

        jdbc.update(
                "update sys.iam_user set pin_failed_count = 0, pin_locked_until = null, last_login_at = ?, last_login_ip = ?, updated_at = ?, version = version + 1 where id = ?",
                now,
                remoteAddress,
                now,
                account.id());
        logLogin(
                account.id(),
                account.username(),
                loginType,
                "SUCCESS",
                terminal,
                remoteAddress,
                userAgent);
        return issue(terminal, account.id(), loginType, true);
    }

    @Transactional(noRollbackFor = BizException.class)
    public TokenPair refresh(TerminalContext terminal, String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank())
            throw new BizException(IamErrors.APP_TOKEN_INVALID);
        OffsetDateTime now = OffsetDateTime.now(clock);
        String hash = sha256(rawRefreshToken);
        List<StoredToken> matches =
                jdbc.query(
                        "select user_id, device_id, login_type, expires_at from sys.iam_app_token where token_hash = ? and token_type = 'REFRESH' and revoked_at is null for update",
                        (rs, n) ->
                                new StoredToken(
                                        rs.getObject("user_id", UUID.class),
                                        rs.getObject("device_id", UUID.class),
                                        rs.getString("login_type"),
                                        rs.getObject("expires_at", OffsetDateTime.class)),
                        hash);
        if (matches.size() != 1
                || !terminal.deviceId().equals(matches.getFirst().deviceId())
                || !matches.getFirst().expiresAt().isAfter(now)
                || users.user(matches.getFirst().userId()).filter(UserRef::active).isEmpty()) {
            throw new BizException(IamErrors.APP_TOKEN_INVALID);
        }
        StoredToken existing = matches.getFirst();
        jdbc.update(
                "update sys.iam_app_token set last_used_at = ? where token_hash = ?", now, hash);
        String accessToken = newToken();
        OffsetDateTime accessExpiresAt =
                now.plusMinutes(parameters.requiredInteger("iam.token.access-minutes"));
        saveToken(
                "ACCESS",
                accessToken,
                existing.userId(),
                terminal.deviceId(),
                existing.loginType(),
                accessExpiresAt,
                now);
        return new TokenPair(
                accessToken,
                rawRefreshToken,
                existing.userId(),
                existing.loginType(),
                accessExpiresAt,
                existing.expiresAt(),
                null);
    }

    @Transactional
    public void logout(TerminalContext terminal, UserPrincipal user) {
        if (user == null) return;
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.update(
                "update sys.iam_app_token set revoked_at = ?, revoke_reason = 'LOGOUT', updated_at = ?, updated_by = ?, version = version + 1 where user_id = ? and device_id = ? and revoked_at is null",
                now,
                now,
                user.userId(),
                user.userId(),
                terminal.deviceId());
        logLogin(user.userId(), user.getUsername(), "LOGOUT", "SUCCESS", terminal, null, null);
    }

    private TokenPair issue(
            TerminalContext terminal,
            UUID userId,
            String loginType,
            boolean includeSharedSessionIdle) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        String access = newToken();
        String refresh = newToken();
        OffsetDateTime accessExpiry =
                now.plusMinutes(parameters.requiredInteger("iam.token.access-minutes"));
        OffsetDateTime refreshExpiry =
                now.plusDays(parameters.requiredInteger("iam.token.refresh-days"));
        Long sharedSessionIdleSeconds = null;
        if (includeSharedSessionIdle && "SHARED".equals(terminal.mode())) {
            int idleMinutes = parameters.requiredInteger("iam.shared-device.idle-minutes");
            if (idleMinutes < 1) throw new IllegalStateException("共用终端空闲退出分钟数必须为正整数");
            sharedSessionIdleSeconds = Math.multiplyExact((long) idleMinutes, 60L);
        }
        saveToken("ACCESS", access, userId, terminal.deviceId(), loginType, accessExpiry, now);
        saveToken("REFRESH", refresh, userId, terminal.deviceId(), loginType, refreshExpiry, now);
        return new TokenPair(
                access,
                refresh,
                userId,
                loginType,
                accessExpiry,
                refreshExpiry,
                sharedSessionIdleSeconds);
    }

    private void saveToken(
            String type,
            String rawToken,
            UUID userId,
            UUID deviceId,
            String loginType,
            OffsetDateTime expiresAt,
            OffsetDateTime now) {
        jdbc.update(
                "insert into sys.iam_app_token (id, created_at, created_by, updated_at, updated_by, version, token_type, token_hash, user_id, device_id, login_type, expires_at) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?)",
                ids.newId(),
                now,
                userId,
                now,
                userId,
                type,
                sha256(rawToken),
                userId,
                deviceId,
                loginType,
                expiresAt);
    }

    private void recordPinFailure(Account account, OffsetDateTime now) {
        int failures = account.pinFailedCount() + 1;
        int maximum = parameters.requiredInteger("iam.pin.max-fails");
        OffsetDateTime lockedUntil =
                failures >= maximum
                        ? now.plusMinutes(parameters.requiredInteger("iam.pin.lock-minutes"))
                        : null;
        jdbc.update(
                "update sys.iam_user set pin_failed_count = ?, pin_locked_until = ?, updated_at = ?, version = version + 1 where id = ?",
                failures,
                lockedUntil,
                now,
                account.id());
    }

    private boolean withinTerminalScope(TerminalContext terminal, UUID personId) {
        if (terminal.ownerOrgId() == null) return false;
        UserRef user = users.userOfPerson(personId).filter(UserRef::active).orElse(null);
        return user != null
                && user.orgUnitId() != null
                && organizations.isUnder(user.orgUnitId(), terminal.ownerOrgId());
    }

    private boolean isSystemAccount(UUID userId) {
        return Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "select user_type = 'SYSTEM' from sys.iam_user where id = ?",
                        Boolean.class,
                        userId));
    }

    private boolean validPinFormat(String pin) {
        int length = parameters.requiredInteger("iam.pin.length");
        return pin.length() == length && pin.matches("[0-9]+") && length > 0;
    }

    private String protectedHash(String value) {
        SensitiveFieldApi.ProtectedValue protectedValue = sensitiveFields.protect(value);
        if (protectedValue.hash() == null || protectedValue.hash().isBlank())
            throw new IllegalStateException("敏感字段保护服务未返回可用摘要");
        return protectedValue.hash();
    }

    private void logLogin(
            UUID userId,
            String username,
            String loginType,
            String result,
            TerminalContext terminal,
            String remoteAddress,
            String userAgent) {
        jdbc.update(
                "insert into sys.iam_login_log (user_id, username, login_type, channel, device_id, ip, user_agent, result, logged_at) values (?, ?, ?, 'APP', ?, ?, ?, ?, ?)",
                userId,
                username,
                loginType,
                terminal.deviceId(),
                remoteAddress,
                IamLoginLog.truncateUserAgent(userAgent),
                result,
                OffsetDateTime.now(clock));
    }

    private void requirePersonal(TerminalContext terminal) {
        if (!"PERSONAL".equals(terminal.mode()))
            throw new BizException(IamErrors.QUICK_LOGIN_REJECTED);
    }

    private void requireShared(TerminalContext terminal) {
        if (!"SHARED".equals(terminal.mode()))
            throw new BizException(IamErrors.QUICK_LOGIN_REJECTED);
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK 缺少 SHA-256", exception);
        }
    }

    private record Account(
            UUID id,
            UUID personId,
            String username,
            String userType,
            String status,
            String pinHash,
            int pinFailedCount,
            OffsetDateTime pinLockedUntil) {}

    private record StoredToken(
            UUID userId, UUID deviceId, String loginType, OffsetDateTime expiresAt) {}

    public record TokenPair(
            String accessToken,
            String refreshToken,
            UUID userId,
            String loginType,
            OffsetDateTime accessExpiresAt,
            OffsetDateTime refreshExpiresAt,
            Long sharedSessionIdleSeconds) {}
}

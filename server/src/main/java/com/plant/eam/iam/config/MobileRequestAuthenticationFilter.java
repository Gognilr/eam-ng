package com.plant.eam.iam.config;

import com.plant.eam.common.security.AuthorityProvider;
import com.plant.eam.common.security.AuthorizationSnapshot;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.iam.domain.IamErrors;
import com.plant.eam.iam.security.DevicePrincipal;
import com.plant.eam.iam.security.TerminalContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/** Establishes mAPI identity only from an allowlisted proxy and an active terminal certificate. */
@Component
final class MobileRequestAuthenticationFilter extends OncePerRequestFilter {

    private static final String ENROLL_PATH = "/mapi/v1/iam/devices/enroll";
    private static final String WIPED_PATH = "/mapi/v1/iam/devices/wiped";
    private static final String CERT_HEADER = "X-Client-Cert-Fingerprint";

    private final JdbcTemplate jdbc;
    private final UserQueryApi users;
    private final AuthorityProvider authorities;
    private final Clock clock;
    private final ObjectMapper objectMapper;
    private final List<IpAddressMatcher> trustedProxies;
    private final List<IpAddressMatcher> enrollmentProxies;

    MobileRequestAuthenticationFilter(
            JdbcTemplate jdbc,
            UserQueryApi users,
            AuthorityProvider authorities,
            Clock clock,
            ObjectMapper objectMapper,
            @Value("${eam.security.trusted-proxies:}") String trustedProxyConfig,
            @Value("${eam.security.enrollment-proxies:}") String enrollmentProxyConfig) {
        this.jdbc = jdbc;
        this.users = users;
        this.authorities = authorities;
        this.clock = clock;
        this.objectMapper = objectMapper;
        this.trustedProxies = matchers(trustedProxyConfig);
        this.enrollmentProxies = matchers(enrollmentProxyConfig);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (!path.startsWith("/mapi/")) {
            chain.doFilter(request, response);
            return;
        }

        if (ENROLL_PATH.equals(path)) {
            if (!matches(enrollmentProxies, request.getRemoteAddr())) {
                writeProblem(response, IamErrors.DEVICE_TRUST_REJECTED);
                return;
            }
            chain.doFilter(request, response);
            return;
        }

        if (!matches(trustedProxies, request.getRemoteAddr())) {
            writeProblem(response, IamErrors.DEVICE_TRUST_REJECTED);
            return;
        }

        String fingerprint = request.getHeader(CERT_HEADER);
        if (fingerprint == null || !fingerprint.strip().matches("[0-9a-fA-F]{64}")) {
            writeProblem(response, IamErrors.DEVICE_CERT_INVALID);
            return;
        }
        fingerprint = fingerprint.strip().toLowerCase(java.util.Locale.ROOT);
        TerminalContext terminal = activeTerminal(fingerprint);
        if (terminal == null) {
            writeProblem(response, IamErrors.DEVICE_CERT_INVALID);
            return;
        }
        if ("DISABLED".equals(terminal.status()) || "WIPED".equals(terminal.status())) {
            writeProblem(response, IamErrors.DEVICE_DISABLED);
            return;
        }
        if ("WIPE_PENDING".equals(terminal.status()) && !WIPED_PATH.equals(path)) {
            writeProblem(response, IamErrors.DEVICE_WIPE_PENDING);
            return;
        }
        if (!"ACTIVE".equals(terminal.status()) && !"WIPE_PENDING".equals(terminal.status())) {
            writeProblem(response, IamErrors.DEVICE_CERT_INVALID);
            return;
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.update(
                "update sys.iam_device set last_seen_at = ?, last_ip = ? where id = ?",
                now,
                request.getRemoteAddr(),
                terminal.deviceId());

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        Authentication authentication;
        try {
            authentication = authenticateToken(request, terminal, now);
        } catch (InvalidMobileTokenException exception) {
            writeProblem(response, IamErrors.APP_TOKEN_INVALID);
            return;
        }
        if (authentication == null) {
            authentication =
                    UsernamePasswordAuthenticationToken.authenticated(
                            new DevicePrincipal(terminal), null, List.of());
        }
        ((AbstractAuthenticationToken) authentication).setDetails(terminal);
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        chain.doFilter(request, response);
    }

    private Authentication authenticateToken(
            HttpServletRequest request, TerminalContext terminal, OffsetDateTime now) {
        String authorization = request.getHeader("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) return null;
        String rawToken = authorization.substring("Bearer ".length()).strip();
        if (rawToken.isEmpty()) return null;
        String tokenHash = sha256(rawToken);
        List<TokenRef> tokenRows =
                jdbc.query(
                        "select user_id, device_id, login_type, expires_at from sys.iam_app_token where token_hash = ? and token_type = 'ACCESS' and revoked_at is null",
                        (rs, n) ->
                                new TokenRef(
                                        rs.getObject("user_id", UUID.class),
                                        rs.getObject("device_id", UUID.class),
                                        rs.getString("login_type"),
                                        rs.getObject("expires_at", OffsetDateTime.class)),
                        tokenHash);
        if (tokenRows.size() != 1
                || !terminal.deviceId().equals(tokenRows.getFirst().deviceId())
                || !tokenRows.getFirst().expiresAt().isAfter(now)) {
            return invalidToken();
        }
        TokenRef token = tokenRows.getFirst();
        UserRef user = users.user(token.userId()).filter(UserRef::active).orElse(null);
        if (user == null) return invalidToken();
        AccountRef account =
                jdbc
                        .query(
                                "select username, must_change_password from sys.iam_user where id = ? and status = 'ACTIVE'",
                                (rs, n) ->
                                        new AccountRef(
                                                rs.getString("username"),
                                                rs.getBoolean("must_change_password")),
                                token.userId())
                        .stream()
                        .findFirst()
                        .orElse(null);
        if (account == null) return invalidToken();
        AuthorizationSnapshot snapshot = authorities.snapshot(token.userId());
        UserPrincipal principal =
                new UserPrincipal(
                        token.userId(),
                        user.personId(),
                        user.orgUnitId(),
                        account.username(),
                        account.mustChangePassword(),
                        snapshot.version(),
                        snapshot.permissions(),
                        terminal.deviceId(),
                        token.loginType(),
                        terminal.deviceKind(),
                        terminal.mode());
        jdbc.update(
                "update sys.iam_app_token set last_used_at = ? where token_hash = ? and last_used_at is distinct from ?",
                now,
                tokenHash,
                now);
        return UsernamePasswordAuthenticationToken.authenticated(
                principal, null, principal.getAuthorities());
    }

    private Authentication invalidToken() {
        throw new InvalidMobileTokenException();
    }

    private TerminalContext activeTerminal(String fingerprint) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        return jdbc
                .query(
                        "select d.id, d.device_no, d.device_kind, d.mode, d.owner_org_id, d.owner_user_id, d.status, c.fingerprint from sys.iam_device_cert c join sys.iam_device d on d.id = c.device_id where c.fingerprint = ? and ((d.status in ('DISABLED', 'WIPED') and c.revoked_at is not null) or (c.status = 'VALID' and c.not_before <= ? and c.not_after > ?))",
                        (rs, n) ->
                                new TerminalContext(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("device_no"),
                                        rs.getString("device_kind"),
                                        rs.getString("mode"),
                                        rs.getObject("owner_org_id", UUID.class),
                                        rs.getObject("owner_user_id", UUID.class),
                                        rs.getString("status"),
                                        rs.getString("fingerprint")),
                        fingerprint,
                        now,
                        now)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private void writeProblem(HttpServletResponse response, IamErrors error) throws IOException {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(error.status(), error.message());
        detail.setTitle(error.message());
        detail.setProperty("code", error.code());
        detail.setProperty("traceId", UUID.randomUUID().toString());
        response.setStatus(error.status().value());
        response.setContentType("application/problem+json");
        objectMapper.writeValue(response.getOutputStream(), detail);
    }

    private static List<IpAddressMatcher> matchers(String addresses) {
        if (addresses == null || addresses.isBlank()) return List.of();
        return java.util.Arrays.stream(addresses.split(","))
                .map(String::strip)
                .filter(value -> !value.isEmpty())
                .map(IpAddressMatcher::new)
                .toList();
    }

    private static boolean matches(List<IpAddressMatcher> matchers, String remoteAddress) {
        return remoteAddress != null
                && matchers.stream().anyMatch(matcher -> matcher.matches(remoteAddress));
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

    private record TokenRef(
            UUID userId, UUID deviceId, String loginType, OffsetDateTime expiresAt) {}

    private record AccountRef(String username, boolean mustChangePassword) {}

    private static final class InvalidMobileTokenException extends RuntimeException {}
}

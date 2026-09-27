package com.plant.eam.iam.web;

import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.common.web.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.app.PasswordPolicyService;
import com.plant.eam.iam.domain.IamErrors;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/iam/auth")
public class AuthController {

    private final AuthenticationManager authenticationManager;
    private final SecurityContextRepository securityContextRepository;
    private final CurrentUserApi currentUserApi;
    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final PasswordPolicyService passwordPolicyService;
    private final ParamApi paramApi;
    private final Clock clock;

    public AuthController(
            AuthenticationManager authenticationManager,
            SecurityContextRepository securityContextRepository,
            CurrentUserApi currentUserApi,
            JdbcTemplate jdbcTemplate,
            PasswordEncoder passwordEncoder,
            PasswordPolicyService passwordPolicyService,
            ParamApi paramApi,
            Clock clock) {
        this.authenticationManager = authenticationManager;
        this.securityContextRepository = securityContextRepository;
        this.currentUserApi = currentUserApi;
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.passwordPolicyService = passwordPolicyService;
        this.paramApi = paramApi;
        this.clock = clock;
    }

    @PostMapping("/login")
    public CurrentUser login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest servletRequest,
            HttpServletResponse servletResponse) {
        Authentication authentication =
                authenticationManager.authenticate(
                        UsernamePasswordAuthenticationToken.unauthenticated(
                                request.username(), request.password()));
        servletRequest
                .getSession(true)
                .setMaxInactiveInterval(
                        Math.multiplyExact(
                                paramApi.requiredInteger("iam.session.idle-minutes"), 60));
        servletRequest.changeSessionId();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        securityContextRepository.saveContext(context, servletRequest, servletResponse);
        return currentUserApi.current();
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        SecurityContextHolder.clearContext();
        if (request.getSession(false) != null) {
            request.getSession(false).invalidate();
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public CurrentUser me() {
        return currentUserApi.current();
    }

    @PostMapping("/change-password")
    @Transactional
    public ResponseEntity<Void> changePassword(
            @Valid @RequestBody ChangePasswordRequest request,
            HttpServletRequest servletRequest,
            HttpServletResponse servletResponse) {
        CurrentUser current = currentUserApi.current();
        String currentHash =
                jdbcTemplate.queryForObject(
                        "select password_hash from sys.iam_user where id = ? and status = 'ACTIVE'",
                        String.class,
                        current.id());
        if (currentHash == null
                || !passwordEncoder.matches(request.currentPassword(), currentHash)) {
            throw new BizException(IamErrors.CURRENT_PASSWORD_INVALID);
        }
        passwordPolicyService.requireCompliant(request.newPassword());
        if (passwordEncoder.matches(request.newPassword(), currentHash)) {
            throw new BizException(IamErrors.PASSWORD_SAME_AS_CURRENT);
        }
        int historyLimit = paramApi.requiredInteger("iam.password.history");
        List<String> previousHashes =
                jdbcTemplate.query(
                        "select password_hash from sys.iam_password_history where user_id = ? order by created_at desc limit ?",
                        (rs, rowNum) -> rs.getString(1),
                        current.id(),
                        historyLimit);
        if (previousHashes.stream()
                .anyMatch(hash -> passwordEncoder.matches(request.newPassword(), hash))) {
            throw new BizException(IamErrors.PASSWORD_RECENTLY_USED);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.iam_password_history (user_id, password_hash, created_at) values (?, ?, ?)",
                current.id(),
                currentHash,
                now);
        jdbcTemplate.update(
                "update sys.iam_user set password_hash = ?, password_changed_at = ?, must_change_password = false, failed_count = 0, locked_until = null, updated_at = ?, version = version + 1 where id = ?",
                passwordEncoder.encode(request.newPassword()),
                now,
                now,
                current.id());
        UserPrincipal oldPrincipal =
                (UserPrincipal)
                        SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        UserPrincipal updatedPrincipal =
                new UserPrincipal(
                        oldPrincipal.userId(),
                        oldPrincipal.personId(),
                        oldPrincipal.orgUnitId(),
                        oldPrincipal.getUsername(),
                        false,
                        current.permissions());
        Authentication updatedAuthentication =
                UsernamePasswordAuthenticationToken.authenticated(
                        updatedPrincipal, null, updatedPrincipal.getAuthorities());
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(updatedAuthentication);
        SecurityContextHolder.setContext(context);
        securityContextRepository.saveContext(context, servletRequest, servletResponse);
        return ResponseEntity.noContent().build();
    }

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {}

    public record ChangePasswordRequest(
            @NotBlank String currentPassword, @NotBlank String newPassword) {}
}

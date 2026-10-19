package com.plant.eam.iam.web;

import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.app.ChangePasswordService;
import com.plant.eam.iam.app.LoginRequestDetails;
import com.plant.eam.iam.app.MobileCredentialService;
import com.plant.eam.iam.app.RecordWebLogoutService;
import com.plant.eam.iam.config.IamSecurityConfiguration;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/iam/auth")
public class AuthController {

    private static final String CSRF_HEADER_NAME = "X-XSRF-TOKEN";
    private static final String CSRF_PARAMETER_NAME = "_csrf";

    private final AuthenticationManager authenticationManager;
    private final SecurityContextRepository securityContextRepository;
    private final CookieCsrfTokenRepository csrfTokenRepository;
    private final CurrentUserApi currentUserApi;
    private final ChangePasswordService changePasswordService;
    private final MobileCredentialService mobileCredentialService;
    private final RecordWebLogoutService recordWebLogoutService;
    private final ParamApi paramApi;

    public AuthController(
            AuthenticationManager authenticationManager,
            SecurityContextRepository securityContextRepository,
            CookieCsrfTokenRepository csrfTokenRepository,
            CurrentUserApi currentUserApi,
            ChangePasswordService changePasswordService,
            MobileCredentialService mobileCredentialService,
            RecordWebLogoutService recordWebLogoutService,
            ParamApi paramApi) {
        this.authenticationManager = authenticationManager;
        this.securityContextRepository = securityContextRepository;
        this.csrfTokenRepository = csrfTokenRepository;
        this.currentUserApi = currentUserApi;
        this.changePasswordService = changePasswordService;
        this.mobileCredentialService = mobileCredentialService;
        this.recordWebLogoutService = recordWebLogoutService;
        this.paramApi = paramApi;
    }

    @PostMapping("/login")
    public CurrentUser login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest servletRequest,
            HttpServletResponse servletResponse) {
        UsernamePasswordAuthenticationToken loginRequest =
                UsernamePasswordAuthenticationToken.unauthenticated(
                        request.username(), request.password());
        loginRequest.setDetails(
                new LoginRequestDetails(
                        servletRequest.getRemoteAddr(), servletRequest.getHeader("User-Agent")));
        Authentication authentication = authenticationManager.authenticate(loginRequest);
        servletRequest
                .getSession(true)
                .setMaxInactiveInterval(
                        Math.multiplyExact(
                                paramApi.requiredInteger("iam.session.idle-minutes"), 60));
        servletRequest.changeSessionId();
        csrfTokenRepository.saveToken(null, servletRequest, servletResponse);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        securityContextRepository.saveContext(context, servletRequest, servletResponse);
        return currentUserApi.current();
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        recordWebLogoutService.record(
                currentUserApi.current(), request.getRemoteAddr(), request.getHeader("User-Agent"));
        SecurityContextHolder.clearContext();
        csrfTokenRepository.saveToken(null, request, response);
        if (request.getSession(false) != null) {
            request.getSession(false).invalidate();
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public CurrentUser me() {
        return currentUserApi.current();
    }

    @GetMapping("/csrf")
    public CsrfTokenResponse csrf(
            @Parameter(hidden = true) CsrfToken csrfToken, HttpServletRequest servletRequest) {
        csrfToken.getToken();
        CsrfToken rawToken =
                (CsrfToken)
                        servletRequest.getAttribute(
                                IamSecurityConfiguration.RAW_CSRF_TOKEN_ATTRIBUTE);
        if (rawToken == null) {
            throw new IllegalStateException("CSRF token 未生成");
        }
        return new CsrfTokenResponse(CSRF_HEADER_NAME, CSRF_PARAMETER_NAME, rawToken.getToken());
    }

    @PostMapping("/change-password")
    public ResponseEntity<Void> changePassword(
            @Valid @RequestBody ChangePasswordRequest request,
            HttpServletRequest servletRequest,
            HttpServletResponse servletResponse) {
        CurrentUser current = currentUserApi.current();
        changePasswordService.changePassword(
                current.id(), request.currentPassword(), request.newPassword());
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
                        oldPrincipal.authorizationVersion(),
                        current.permissions(),
                        oldPrincipal.deviceId(),
                        oldPrincipal.loginType(),
                        oldPrincipal.deviceKind(),
                        oldPrincipal.deviceMode());
        Authentication updatedAuthentication =
                UsernamePasswordAuthenticationToken.authenticated(
                        updatedPrincipal, null, updatedPrincipal.getAuthorities());
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(updatedAuthentication);
        SecurityContextHolder.setContext(context);
        securityContextRepository.saveContext(context, servletRequest, servletResponse);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/set-pin")
    public ResponseEntity<Void> setPin(@Valid @RequestBody SetPinRequest request) {
        mobileCredentialService.setCurrentPin(request.currentPassword(), request.pin());
        return ResponseEntity.noContent().build();
    }

    public record LoginRequest(
            @NotBlank @Size(max = 50) String username, @NotBlank String password) {}

    public record CsrfTokenResponse(String headerName, String parameterName, String token) {}

    public record ChangePasswordRequest(
            @NotBlank String currentPassword, @NotBlank String newPassword) {}

    public record SetPinRequest(@NotBlank String currentPassword, @NotBlank String pin) {}
}

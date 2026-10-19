package com.plant.eam.iam.web;

import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.app.ChangePasswordService;
import com.plant.eam.iam.app.MobileAuthenticationService;
import com.plant.eam.iam.app.MobileAuthenticationService.TokenPair;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.iam.security.TerminalContextAccess;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/mapi/v1/iam/auth")
public class MobileAuthController {

    private final MobileAuthenticationService authentication;
    private final CurrentUserApi currentUserApi;
    private final ChangePasswordService changePasswordService;

    public MobileAuthController(
            MobileAuthenticationService authentication,
            CurrentUserApi currentUserApi,
            ChangePasswordService changePasswordService) {
        this.authentication = authentication;
        this.currentUserApi = currentUserApi;
        this.changePasswordService = changePasswordService;
    }

    @PostMapping("/login")
    public TokenResponse login(
            @Valid @RequestBody PasswordLoginRequest request, HttpServletRequest servletRequest) {
        TerminalContext terminal = TerminalContextAccess.current();
        return response(
                authentication.passwordLogin(
                        terminal,
                        request.username(),
                        request.password(),
                        servletRequest.getRemoteAddr(),
                        servletRequest.getHeader("User-Agent")));
    }

    @PostMapping("/quick-login")
    public TokenResponse quickLogin(
            @Valid @RequestBody QuickLoginRequest request, HttpServletRequest servletRequest) {
        TerminalContext terminal = TerminalContextAccess.current();
        return response(
                authentication.quickLogin(
                        terminal,
                        request.credentialType(),
                        request.credential(),
                        request.pin(),
                        servletRequest.getRemoteAddr(),
                        servletRequest.getHeader("User-Agent")));
    }

    @PostMapping("/refresh")
    public TokenResponse refresh(@Valid @RequestBody RefreshRequest request) {
        return response(
                authentication.refresh(TerminalContextAccess.current(), request.refreshToken()));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout() {
        Object principal =
                SecurityContextHolder.getContext().getAuthentication() == null
                        ? null
                        : SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        authentication.logout(
                TerminalContextAccess.current(),
                principal instanceof UserPrincipal user ? user : null);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public CurrentUser me() {
        return currentUserApi.current();
    }

    @PostMapping("/change-password")
    public ResponseEntity<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        changePasswordService.changePassword(
                currentUserApi.current().id(), request.currentPassword(), request.newPassword());
        return ResponseEntity.noContent().build();
    }

    private static TokenResponse response(TokenPair pair) {
        return new TokenResponse(
                pair.accessToken(),
                pair.refreshToken(),
                pair.userId(),
                pair.loginType(),
                pair.accessExpiresAt(),
                pair.refreshExpiresAt(),
                pair.sharedSessionIdleSeconds());
    }

    @Schema(name = "IamMobilePasswordLoginRequest")
    public record PasswordLoginRequest(
            @NotBlank @Size(max = 50) String username, @NotBlank String password) {}

    @Schema(name = "IamMobileQuickLoginRequest")
    public record QuickLoginRequest(
            @NotBlank String credentialType, @NotBlank String credential, @NotBlank String pin) {}

    @Schema(name = "IamMobileRefreshRequest")
    public record RefreshRequest(@NotBlank String refreshToken) {}

    @Schema(name = "IamMobileChangePasswordRequest")
    public record ChangePasswordRequest(
            @NotBlank String currentPassword, @NotBlank String newPassword) {}

    @Schema(name = "IamMobileTokenResponse")
    public record TokenResponse(
            String accessToken,
            String refreshToken,
            UUID userId,
            String loginType,
            OffsetDateTime accessExpiresAt,
            OffsetDateTime refreshExpiresAt,
            Long sharedSessionIdleSeconds) {}
}

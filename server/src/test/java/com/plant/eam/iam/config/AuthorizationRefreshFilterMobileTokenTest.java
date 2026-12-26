package com.plant.eam.iam.config;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.plant.eam.common.security.AuthorityProvider;
import com.plant.eam.common.security.AuthorizationSnapshot;
import com.plant.eam.common.security.UserPrincipal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;

@DisplayName("移动令牌权限上下文不写入 Web Session")
class AuthorizationRefreshFilterMobileTokenTest {

    @Test
    // AC-AUTHZ-001 的过滤器单元回归，实际权限场景见 AC_AUTHZ_001_EffectiveDateTest。
    @DisplayName("同一版本的 Web 请求提交前移除到期权限并保留有效权限")
    void sameVersionMustNotKeepExpiredGrants() throws Exception {
        AuthorityProvider authorities = mock(AuthorityProvider.class);
        SecurityContextRepository sessions = mock(SecurityContextRepository.class);
        UUID id = UUID.randomUUID();
        var principal =
                new UserPrincipal(
                        id,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "fixture",
                        false,
                        7,
                        List.of("demo:request:read", "demo:request:write"));
        when(authorities.snapshot(id))
                .thenReturn(new AuthorizationSnapshot(7, List.of("demo:request:read")));
        SecurityContextHolder.getContext()
                .setAuthentication(
                        org.springframework.security.authentication
                                .UsernamePasswordAuthenticationToken.authenticated(
                                principal, null, principal.getAuthorities()));
        var filter = new AuthorizationRefreshFilter(authorities, sessions);
        var request = new MockHttpServletRequest("POST", "/fixture");
        var response = new MockHttpServletResponse();
        filter.doFilter(
                request,
                response,
                (req, res) ->
                        org.assertj.core.api.Assertions.assertThat(
                                        SecurityContextHolder.getContext()
                                                .getAuthentication()
                                                .getAuthorities()
                                                .stream()
                                                .map(
                                                        org.springframework.security.core
                                                                        .GrantedAuthority
                                                                ::getAuthority)
                                                .toList())
                                .containsExactly("demo:request:read"));
        verify(sessions).saveContext(SecurityContextHolder.getContext(), request, response);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("移动身份版本变化时由每请求认证刷新权限，不持久化到 HTTP Session")
    void mobilePrincipalIsNotPersistedAsWebSession() throws Exception {
        AuthorityProvider authorities = mock(AuthorityProvider.class);
        SecurityContextRepository sessions = mock(SecurityContextRepository.class);
        UUID userId = UUID.randomUUID();
        UserPrincipal principal =
                new UserPrincipal(
                        userId,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "mobile-user",
                        false,
                        1,
                        List.of("inspection:task:execute"),
                        UUID.randomUUID(),
                        "QR_PIN",
                        "EX_PAD",
                        "SHARED");
        when(authorities.snapshot(userId))
                .thenReturn(new AuthorizationSnapshot(2, List.of("inspection:task:execute")));
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                org.springframework.security.authentication.UsernamePasswordAuthenticationToken
                        .authenticated(principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);

        AuthorizationRefreshFilter filter = new AuthorizationRefreshFilter(authorities, sessions);
        filter.doFilter(
                new MockHttpServletRequest(),
                new MockHttpServletResponse(),
                (request, response) -> {});

        verify(sessions, never())
                .saveContext(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());
    }
}

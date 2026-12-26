package com.plant.eam.iam.config;

import com.plant.eam.common.security.AuthorityProvider;
import com.plant.eam.common.security.AuthorizationSnapshot;
import com.plant.eam.common.security.UserPrincipal;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

/** Refreshes persisted session permissions when the version or the effective grants change. */
final class AuthorizationRefreshFilter extends OncePerRequestFilter {

    private final AuthorityProvider authorityProvider;
    private final SecurityContextRepository securityContextRepository;

    AuthorizationRefreshFilter(
            AuthorityProvider authorityProvider,
            SecurityContextRepository securityContextRepository) {
        this.authorityProvider = authorityProvider;
        this.securityContextRepository = securityContextRepository;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null
                && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof UserPrincipal principal
                && principal.deviceId() == null) {
            AuthorizationSnapshot snapshot = authorityProvider.snapshot(principal.userId());
            if (principal.authorizationVersion() != snapshot.version()
                    || !principal.getAuthorities().stream()
                            .map(org.springframework.security.core.GrantedAuthority::getAuthority)
                            .toList()
                            .equals(snapshot.permissions())) {
                UserPrincipal refreshed =
                        new UserPrincipal(
                                principal.userId(),
                                principal.personId(),
                                principal.orgUnitId(),
                                principal.getUsername(),
                                principal.mustChangePassword(),
                                snapshot.version(),
                                snapshot.permissions(),
                                principal.deviceId(),
                                principal.loginType(),
                                principal.deviceKind(),
                                principal.deviceMode());
                UsernamePasswordAuthenticationToken refreshedAuthentication =
                        UsernamePasswordAuthenticationToken.authenticated(
                                refreshed, null, refreshed.getAuthorities());
                refreshedAuthentication.setDetails(authentication.getDetails());
                SecurityContext context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(refreshedAuthentication);
                SecurityContextHolder.setContext(context);
                securityContextRepository.saveContext(context, request, response);
            }
        }
        filterChain.doFilter(request, response);
    }
}

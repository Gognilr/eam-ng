package com.plant.eam.iam.config;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.security.AuthorityProvider;
import com.plant.eam.common.security.LocalHealthProbeAccess;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.app.IamAuthenticationProvider;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.ProblemDetail;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableMethodSecurity
public class IamSecurityConfiguration {

    public static final String RAW_CSRF_TOKEN_ATTRIBUTE =
            IamSecurityConfiguration.class.getName() + ".rawCsrfToken";

    @Bean
    PasswordEncoder passwordEncoder() {
        return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }

    @Bean
    AuthenticationManager authenticationManager(IamAuthenticationProvider provider) {
        return new ProviderManager(provider);
    }

    @Bean
    SecurityContextRepository securityContextRepository() {
        HttpSessionSecurityContextRepository repository =
                new HttpSessionSecurityContextRepository();
        repository.setDisableUrlRewriting(true);
        return repository;
    }

    @Bean
    CookieCsrfTokenRepository csrfTokenRepository() {
        return CookieCsrfTokenRepository.withHttpOnlyFalse();
    }

    @Bean
    FilterRegistrationBean<MobileRequestAuthenticationFilter> mobileFilterRegistration(
            MobileRequestAuthenticationFilter filter) {
        FilterRegistrationBean<MobileRequestAuthenticationFilter> registration =
                new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    SecurityFilterChain eamSecurityFilterChain(
            HttpSecurity http,
            SecurityContextRepository securityContextRepository,
            CookieCsrfTokenRepository csrfTokenRepository,
            AuthorityProvider authorityProvider,
            ObjectMapper objectMapper,
            Environment environment,
            MobileRequestAuthenticationFilter mobileRequestAuthenticationFilter)
            throws Exception {
        http.csrf(
                        csrf ->
                                csrf.csrfTokenRepository(csrfTokenRepository)
                                        .ignoringRequestMatchers("/api/v1/integration/inbound/**")
                                        .ignoringRequestMatchers("/mapi/**")
                                        .csrfTokenRequestHandler(
                                                new CookieSpaCsrfTokenRequestHandler()))
                .securityContext(
                        context ->
                                context.securityContextRepository(securityContextRepository)
                                        .requireExplicitSave(true))
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(
                        authorize -> {
                            authorize.requestMatchers("/api/v1/iam/auth/login").permitAll();
                            authorize.requestMatchers("/api/v1/iam/auth/csrf").permitAll();
                            authorize
                                    .requestMatchers(LocalHealthProbeAccess.PATH)
                                    .access(
                                            (authentication, context) ->
                                                    new AuthorizationDecision(
                                                            LocalHealthProbeAccess.allows(
                                                                    context.getRequest())));
                            authorize.requestMatchers("/api/v1/integration/inbound/**").permitAll();
                            authorize.requestMatchers("/mapi/v1/iam/devices/enroll").permitAll();
                            if (environment.acceptsProfiles(Profiles.of("dev", "test"))) {
                                authorize
                                        .requestMatchers(
                                                "/api/v1/openapi.json",
                                                "/swagger-ui/**",
                                                "/v3/api-docs/**")
                                        .permitAll();
                            }
                            authorize
                                    .anyRequest()
                                    .access(
                                            (authentication, context) -> {
                                                var current = authentication.get();
                                                if (current == null
                                                        || !current.isAuthenticated()
                                                        || current
                                                                instanceof
                                                                AnonymousAuthenticationToken) {
                                                    return new AuthorizationDecision(false);
                                                }
                                                if (current.getPrincipal()
                                                                instanceof UserPrincipal principal
                                                        && principal.mustChangePassword()) {
                                                    return new AuthorizationDecision(
                                                            allowedDuringPasswordChange(
                                                                    context.getRequest()
                                                                            .getMethod(),
                                                                    context.getRequest()
                                                                            .getRequestURI(),
                                                                    context.getRequest()
                                                                            .getContextPath()));
                                                }
                                                String requestPath =
                                                        context.getRequest()
                                                                .getRequestURI()
                                                                .substring(
                                                                        context.getRequest()
                                                                                .getContextPath()
                                                                                .length());
                                                if (requestPath.equals("/actuator")
                                                        || requestPath.startsWith("/actuator/")) {
                                                    return new AuthorizationDecision(
                                                            current.getAuthorities().stream()
                                                                    .anyMatch(
                                                                            a ->
                                                                                    a.getAuthority()
                                                                                            .equals(
                                                                                                    "ops:health:view")));
                                                }
                                                return new AuthorizationDecision(true);
                                            });
                        })
                .exceptionHandling(
                        errors ->
                                errors.authenticationEntryPoint(
                                                (request, response, exception) ->
                                                        writeProblem(
                                                                response,
                                                                objectMapper,
                                                                CommonErrors
                                                                        .AUTHENTICATION_REQUIRED))
                                        .accessDeniedHandler(accessDeniedHandler(objectMapper)));
        http.addFilterBefore(mobileRequestAuthenticationFilter, AuthorizationFilter.class);
        http.addFilterAfter(
                new AuthorizationRefreshFilter(authorityProvider, securityContextRepository),
                MobileRequestAuthenticationFilter.class);
        return http.build();
    }

    static boolean allowedDuringPasswordChange(
            String method, String requestUri, String contextPath) {
        String path = requestUri.substring(contextPath.length());
        return ("GET".equals(method)
                        && ("/api/v1/iam/auth/me".equals(path)
                                || "/mapi/v1/iam/auth/me".equals(path)))
                || ("POST".equals(method)
                        && ("/api/v1/iam/auth/change-password".equals(path)
                                || "/mapi/v1/iam/auth/change-password".equals(path)
                                || "/api/v1/iam/auth/logout".equals(path)));
    }

    private static AccessDeniedHandler accessDeniedHandler(ObjectMapper objectMapper) {
        return (request, response, exception) ->
                writeProblem(response, objectMapper, CommonErrors.ACCESS_DENIED);
    }

    private static final class CookieSpaCsrfTokenRequestHandler implements CsrfTokenRequestHandler {

        private static final String CSRF_HEADER_NAME = "X-XSRF-TOKEN";
        private final XorCsrfTokenRequestAttributeHandler xor =
                new XorCsrfTokenRequestAttributeHandler();

        @Override
        public void handle(
                jakarta.servlet.http.HttpServletRequest request,
                jakarta.servlet.http.HttpServletResponse response,
                java.util.function.Supplier<CsrfToken> csrfToken) {
            xor.handle(
                    request,
                    response,
                    () -> {
                        CsrfToken token = csrfToken.get();
                        request.setAttribute(RAW_CSRF_TOKEN_ATTRIBUTE, token);
                        return token;
                    });
        }

        @Override
        public String resolveCsrfTokenValue(
                jakarta.servlet.http.HttpServletRequest request, CsrfToken csrfToken) {
            String headerToken = request.getHeader(CSRF_HEADER_NAME);
            if (headerToken != null && !headerToken.isBlank()) {
                return headerToken;
            }
            return xor.resolveCsrfTokenValue(request, csrfToken);
        }
    }

    private static void writeProblem(
            jakarta.servlet.http.HttpServletResponse response,
            ObjectMapper objectMapper,
            CommonErrors error)
            throws java.io.IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(error.status(), error.message());
        problem.setTitle(error.message());
        problem.setProperty("code", error.code());
        response.setStatus(error.status().value());
        response.setContentType("application/problem+json");
        objectMapper.writeValue(response.getOutputStream(), problem);
    }
}

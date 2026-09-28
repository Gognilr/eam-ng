package com.plant.eam.iam.config;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.security.AuthorityProvider;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.app.IamAuthenticationProvider;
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
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableMethodSecurity
public class IamSecurityConfiguration {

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
    SecurityFilterChain eamSecurityFilterChain(
            HttpSecurity http,
            SecurityContextRepository securityContextRepository,
            AuthorityProvider authorityProvider,
            ObjectMapper objectMapper,
            Environment environment)
            throws Exception {
        http.csrf(csrf -> csrf.csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse()))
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
        http.addFilterBefore(
                new AuthorizationRefreshFilter(authorityProvider, securityContextRepository),
                AuthorizationFilter.class);
        return http.build();
    }

    private static boolean allowedDuringPasswordChange(
            String method, String requestUri, String contextPath) {
        String path = requestUri.substring(contextPath.length());
        return ("GET".equals(method) && "/api/v1/iam/auth/me".equals(path))
                || ("POST".equals(method)
                        && ("/api/v1/iam/auth/change-password".equals(path)
                                || "/api/v1/iam/auth/logout".equals(path)));
    }

    private static AccessDeniedHandler accessDeniedHandler(ObjectMapper objectMapper) {
        return (request, response, exception) ->
                writeProblem(response, objectMapper, CommonErrors.ACCESS_DENIED);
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

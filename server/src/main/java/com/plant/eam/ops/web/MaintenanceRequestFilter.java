package com.plant.eam.ops.web;

import com.plant.eam.common.security.MaintenanceGate;
import com.plant.eam.ops.app.MaintenanceProblems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.ProblemDetail;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

final class MaintenanceRequestFilter extends OncePerRequestFilter {

    private final MaintenanceGate gate;
    private final ObjectMapper objectMapper;

    MaintenanceRequestFilter(MaintenanceGate gate, ObjectMapper objectMapper) {
        this.gate = gate;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (isReadOnly(request.getMethod()) || isMaintenanceControl(request)) {
            chain.doFilter(request, response);
            return;
        }
        MaintenanceGate.Admission admission = gate.tryAcquireWrite();
        if (admission == null) {
            writeMaintenanceProblem(response);
            return;
        }
        var lifecycle = new MaintenanceCallableAdmission(admission);
        try {
            WebAsyncUtils.getAsyncManager(request)
                    .registerCallableInterceptor(MaintenanceCallableAdmission.class, lifecycle);
            chain.doFilter(request, response);
        } finally {
            lifecycle.filterFinished(request.isAsyncStarted());
        }
    }

    private static boolean isReadOnly(String method) {
        return "GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method);
    }

    private static boolean isMaintenanceControl(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return "/api/v1/iam/auth/login".equals(path)
                || "/api/v1/iam/auth/csrf".equals(path)
                || ("POST".equals(request.getMethod())
                        && ("/api/v1/ops/maintenance-notices".equals(path)
                                || path.matches(
                                        "/api/v1/ops/maintenance-notices/[0-9a-fA-F-]{36}/actions/(start|cancel|complete|min-app-version)")));
    }

    private void writeMaintenanceProblem(HttpServletResponse response) throws IOException {
        ProblemDetail problem = MaintenanceProblems.locked();
        response.setStatus(problem.getStatus());
        response.setContentType("application/problem+json");
        objectMapper.writeValue(response.getOutputStream(), problem);
    }
}

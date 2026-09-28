package com.plant.eam.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;

class ProblemDetailsAdviceTest {

    private final ProblemDetailsAdvice advice = new ProblemDetailsAdvice();

    @Test
    @DisplayName("无权限异常返回带 COMMON-403 的 ProblemDetail")
    void accessDeniedUsesStandardProblemDetail() {
        ProblemDetail problem =
                advice.handleAccessDenied(new AccessDeniedException("private detail"));

        assertThat(problem.getStatus()).isEqualTo(403);
        assertThat(problem.getTitle()).isEqualTo("没有执行此操作的权限");
        assertThat(problem.getDetail()).isEqualTo("没有执行此操作的权限");
        assertThat(problem.getProperties()).containsEntry("code", "COMMON-403");
        assertThat(problem.getProperties()).containsKey("traceId");
    }
}

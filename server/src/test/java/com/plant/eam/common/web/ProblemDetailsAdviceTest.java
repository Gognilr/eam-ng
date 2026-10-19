package com.plant.eam.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;

class ProblemDetailsAdviceTest {

    private final ProblemDetailsAdvice advice = new ProblemDetailsAdvice();

    @RestController
    static class ValidationController {
        @GetMapping("/required-query")
        void requiredQuery(@RequestParam java.util.UUID value) {}

        @PostMapping("/validation-test")
        void validate(@Valid @RequestBody ValidationRequest request) {}
    }

    record ValidationRequest(@Size(max = 1) String value) {}

    @Test
    @DisplayName("Q-466 缺查询参数及无效UUID返回固定400且不回显拒绝值")
    void queryBindingErrorsUseBadRequestWithoutDetails() throws Exception {
        var mvc =
                MockMvcBuilders.standaloneSetup(new ValidationController())
                        .setControllerAdvice(advice)
                        .build();
        for (String url :
                new String[] {"/required-query", "/required-query?value=private-invalid-uuid"}) {
            var json =
                    mvc.perform(
                                    org.springframework.test.web.servlet.request
                                            .MockMvcRequestBuilders.get(url))
                            .andExpect(
                                    org.springframework.test.web.servlet.result
                                            .MockMvcResultMatchers.status()
                                            .isBadRequest())
                            .andExpect(
                                    org.springframework.test.web.servlet.result
                                            .MockMvcResultMatchers.jsonPath("$.code")
                                            .value("COMMON-400"))
                            .andReturn()
                            .getResponse()
                            .getContentAsString();
            assertThat(json)
                    .doesNotContain(
                            "private-invalid-uuid",
                            "MissingServletRequestParameterException",
                            "MethodArgumentTypeMismatchException");
        }
    }

    @Test
    @DisplayName("Q-447 字段校验返回固定400且不泄露拒绝值")
    void validationUsesBadRequestWithoutRejectedValue() throws Exception {
        var mvc =
                MockMvcBuilders.standaloneSetup(new ValidationController())
                        .setControllerAdvice(advice)
                        .build();
        var result =
                mvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .post("/validation-test")
                                        .contentType("application/json")
                                        .content("{\"value\":\"private-rejected-value\"}"))
                        .andExpect(
                                org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                        .status()
                                        .isBadRequest())
                        .andExpect(
                                org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                        .jsonPath("$.code")
                                        .value("COMMON-400"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        assertThat(result)
                .doesNotContain(
                        "private-rejected-value",
                        "ValidationRequest",
                        "MethodArgumentNotValidException");
    }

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

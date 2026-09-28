package com.plant.eam.common.web;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ProblemDetailsAdvice {

    @ExceptionHandler(BizException.class)
    ProblemDetail handle(BizException exception) {
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(exception.status(), exception.getMessage());
        detail.setTitle(exception.getMessage());
        detail.setProperty("code", exception.code());
        detail.setProperty("traceId", UUID.randomUUID().toString());
        return detail;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail handle(IllegalArgumentException exception) {
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.UNPROCESSABLE_ENTITY, exception.getMessage());
        detail.setTitle("请求不符合业务规则");
        detail.setProperty("code", CommonErrors.VALIDATION_FAILED.code());
        detail.setProperty("traceId", UUID.randomUUID().toString());
        return detail;
    }

    @ExceptionHandler(AuthenticationException.class)
    ProblemDetail handle(AuthenticationException exception) {
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, exception.getMessage());
        detail.setTitle("登录失败");
        detail.setProperty("code", CommonErrors.AUTHENTICATION_REQUIRED.code());
        detail.setProperty("traceId", UUID.randomUUID().toString());
        return detail;
    }

    @ExceptionHandler(AccessDeniedException.class)
    ProblemDetail handleAccessDenied(AccessDeniedException exception) {
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(
                        CommonErrors.ACCESS_DENIED.status(), CommonErrors.ACCESS_DENIED.message());
        detail.setTitle(CommonErrors.ACCESS_DENIED.message());
        detail.setProperty("code", CommonErrors.ACCESS_DENIED.code());
        detail.setProperty("traceId", UUID.randomUUID().toString());
        return detail;
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail handleUnexpected(Exception exception) {
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(
                        CommonErrors.INTERNAL_ERROR.status(),
                        CommonErrors.INTERNAL_ERROR.message());
        detail.setTitle(CommonErrors.INTERNAL_ERROR.message());
        detail.setProperty("code", CommonErrors.INTERNAL_ERROR.code());
        detail.setProperty("traceId", UUID.randomUUID().toString());
        return detail;
    }
}

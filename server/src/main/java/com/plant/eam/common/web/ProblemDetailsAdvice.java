package com.plant.eam.common.web;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.TooManyRequestsException;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ProblemDetailsAdvice {

    // Q-441：保留严格JSON解析，不回显请求正文或底层异常。
    // Q-447：字段校验同样返回400，不回显拒绝值或异常内容。
    @ExceptionHandler({
        HttpMessageNotReadableException.class,
        MethodArgumentNotValidException.class,
        MissingServletRequestParameterException.class,
        MethodArgumentTypeMismatchException.class
    })
    ProblemDetail handleUnreadableRequest(Exception exception) {
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(
                        CommonErrors.BAD_REQUEST.status(), CommonErrors.BAD_REQUEST.message());
        detail.setTitle(CommonErrors.BAD_REQUEST.message());
        detail.setProperty("code", CommonErrors.BAD_REQUEST.code());
        detail.setProperty("traceId", UUID.randomUUID().toString());
        return detail;
    }

    @ExceptionHandler(BizException.class)
    ProblemDetail handle(BizException exception) {
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(exception.status(), exception.getMessage());
        detail.setTitle(exception.getMessage());
        detail.setProperty("code", exception.code());
        detail.setProperty("traceId", UUID.randomUUID().toString());
        return detail;
    }

    @ExceptionHandler(TooManyRequestsException.class)
    ResponseEntity<ProblemDetail> handleTooManyRequests(TooManyRequestsException exception) {
        ProblemDetail detail =
                ProblemDetail.forStatusAndDetail(
                        CommonErrors.TOO_MANY_REQUESTS.status(), exception.getMessage());
        detail.setTitle(exception.getMessage());
        detail.setProperty("code", CommonErrors.TOO_MANY_REQUESTS.code());
        detail.setProperty("traceId", UUID.randomUUID().toString());
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, Long.toString(exception.retryAfterSeconds()));
        return ResponseEntity.status(CommonErrors.TOO_MANY_REQUESTS.status())
                .headers(headers)
                .body(detail);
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

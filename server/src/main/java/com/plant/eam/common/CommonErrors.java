package com.plant.eam.common;

import org.springframework.http.HttpStatus;

public enum CommonErrors implements ErrorCode {
    BAD_REQUEST("COMMON-400", "请求参数无效", HttpStatus.BAD_REQUEST),
    AUTHENTICATION_REQUIRED("COMMON-401", "请先登录", HttpStatus.UNAUTHORIZED),
    ACCESS_DENIED("COMMON-403", "没有执行此操作的权限", HttpStatus.FORBIDDEN),
    NOT_FOUND("COMMON-404", "资源不存在", HttpStatus.NOT_FOUND),
    TOO_MANY_REQUESTS("COMMON-429", "登录请求过于频繁，请稍后重试", HttpStatus.TOO_MANY_REQUESTS),
    VERSION_CONFLICT("COMMON-409-VERSION", "记录已被其他操作更新", HttpStatus.CONFLICT),
    VALIDATION_FAILED("COMMON-422", "请求不符合业务规则", HttpStatus.UNPROCESSABLE_ENTITY),
    MODULE_DISABLED("COMMON-MODULE-DISABLED", "模块未启用", HttpStatus.NOT_FOUND),
    INTERNAL_ERROR("COMMON-500", "系统暂时无法处理请求", HttpStatus.INTERNAL_SERVER_ERROR);

    private final String code;
    private final String message;
    private final HttpStatus status;

    CommonErrors(String code, String message, HttpStatus status) {
        this.code = code;
        this.message = message;
        this.status = status;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String message() {
        return message;
    }

    @Override
    public HttpStatus status() {
        return status;
    }
}

package com.plant.eam.config.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum ConfigErrors implements ErrorCode {
    REQUIRED_PARAMETER_MISSING("CFG-001", "缺少系统参数：{0}", HttpStatus.INTERNAL_SERVER_ERROR),
    INVALID_PARAMETER_FORMAT("CFG-002", "系统参数格式无效：{0}", HttpStatus.INTERNAL_SERVER_ERROR);

    private final String code;
    private final String message;
    private final HttpStatus status;

    ConfigErrors(String code, String message, HttpStatus status) {
        this.code = code;
        this.message = message;
        this.status = status;
    }

    public String code() {
        return code;
    }

    public String message() {
        return message;
    }

    public HttpStatus status() {
        return status;
    }
}

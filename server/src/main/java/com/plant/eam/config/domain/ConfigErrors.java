package com.plant.eam.config.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum ConfigErrors implements ErrorCode {
    REQUIRED_PARAMETER_MISSING("CFG-001", "缺少系统参数：{0}", HttpStatus.INTERNAL_SERVER_ERROR),
    INVALID_PARAMETER_FORMAT("CFG-002", "系统参数格式无效：{0}", HttpStatus.INTERNAL_SERVER_ERROR),
    CONFIGURATION_NOT_FOUND("CFG-003", "配置不存在：{0}", HttpStatus.NOT_FOUND),
    BUILTIN_CONFIGURATION_IMMUTABLE("CFG-004", "内置配置不可执行此操作：{0}", HttpStatus.CONFLICT),
    CONFIGURATION_INVALID("CFG-005", "配置内容无效：{0}", HttpStatus.UNPROCESSABLE_ENTITY),
    CONFIGURATION_CONFLICT("CFG-006", "配置版本或状态已变化：{0}", HttpStatus.CONFLICT),
    CONFIG_PACKAGE_INVALID("CFG-007", "配置包无效：{0}", HttpStatus.UNPROCESSABLE_ENTITY),
    CONFIG_PACKAGE_INCOMPATIBLE("CFG-008", "配置包与当前系统版本不兼容：{0}", HttpStatus.CONFLICT),
    CONFIG_PACKAGE_STATE_INVALID("CFG-009", "配置包当前状态不允许此操作：{0}", HttpStatus.CONFLICT);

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

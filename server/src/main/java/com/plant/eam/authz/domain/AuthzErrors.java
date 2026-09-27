package com.plant.eam.authz.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum AuthzErrors implements ErrorCode {
    UNKNOWN_ORGANIZATION_SCOPE("AUTHZ-001", "数据范围规则包含未知组织范围", HttpStatus.INTERNAL_SERVER_ERROR);

    private final String code;
    private final String message;
    private final HttpStatus status;

    AuthzErrors(String code, String message, HttpStatus status) {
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

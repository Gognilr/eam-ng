package com.plant.eam.audit.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum AuditErrors implements ErrorCode {
    NOT_FOUND("AUD-001", "审计对象不存在", HttpStatus.NOT_FOUND),
    IDENTITY_REJECTED("AUD-002", "签名身份验证失败或提供方不可用", HttpStatus.UNPROCESSABLE_ENTITY),
    CONTENT_UNAVAILABLE("AUD-003", "签名内容提供方不可用", HttpStatus.UNPROCESSABLE_ENTITY),
    POLICY_MISSING("AUD-004", "签名用途没有有效策略", HttpStatus.UNPROCESSABLE_ENTITY),
    INK_REQUIRED("AUD-005", "签名笔迹证据缺失或不符合策略", HttpStatus.UNPROCESSABLE_ENTITY),
    TRACKING_INVALID("AUD-006", "字段追踪声明或更新结果无效", HttpStatus.CONFLICT);
    private final String code;
    private final String message;
    private final HttpStatus status;

    AuditErrors(String code, String message, HttpStatus status) {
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

package com.plant.eam.iam.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum IamErrors implements ErrorCode {
    PASSWORD_TOO_SHORT("IAM-001", "新口令长度不符合当前策略", HttpStatus.UNPROCESSABLE_ENTITY),
    PASSWORD_COMPLEXITY("IAM-002", "新口令复杂度不符合当前策略", HttpStatus.UNPROCESSABLE_ENTITY),
    CURRENT_PASSWORD_INVALID("IAM-003", "当前口令不正确", HttpStatus.UNPROCESSABLE_ENTITY),
    PASSWORD_SAME_AS_CURRENT("IAM-004", "新口令不能与当前口令相同", HttpStatus.UNPROCESSABLE_ENTITY),
    PASSWORD_RECENTLY_USED("IAM-005", "新口令不能与近期使用过的口令相同", HttpStatus.UNPROCESSABLE_ENTITY),
    ACCOUNT_NOT_LOCKED("IAM-006", "账号当前未锁定，不能执行解锁", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus status;

    IamErrors(String code, String message, HttpStatus status) {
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

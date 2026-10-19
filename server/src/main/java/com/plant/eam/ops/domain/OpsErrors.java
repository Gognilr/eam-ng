package com.plant.eam.ops.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum OpsErrors implements ErrorCode {
    PERMISSION_DENIED("OPS-001", "没有该运维操作权限", HttpStatus.FORBIDDEN),
    INVALID_CONFIGURATION("OPS-002", "运维配置无效", HttpStatus.UNPROCESSABLE_ENTITY),
    NOT_FOUND("OPS-003", "运维记录不存在", HttpStatus.NOT_FOUND),
    STATE_CONFLICT("OPS-004", "运维记录状态不允许此动作", HttpStatus.CONFLICT),
    INVALID_FEEDBACK("OPS-005", "问题反馈格式无效", HttpStatus.UNPROCESSABLE_ENTITY),
    MAINTENANCE_LOCKED("OPS-006", "系统维护中，暂不接受写入操作", HttpStatus.SERVICE_UNAVAILABLE);
    private final String code;
    private final String message;
    private final HttpStatus status;

    OpsErrors(String code, String message, HttpStatus status) {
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

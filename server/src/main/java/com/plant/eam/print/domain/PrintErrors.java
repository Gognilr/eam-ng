package com.plant.eam.print.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum PrintErrors implements ErrorCode {
    NOT_FOUND("PRT-001", "打印模板或单据不存在", HttpStatus.NOT_FOUND),
    INVALID_TEMPLATE("PRT-002", "打印模板格式或内容不安全", HttpStatus.UNPROCESSABLE_ENTITY),
    STATE_CONFLICT("PRT-003", "打印模板版本状态不允许此动作", HttpStatus.CONFLICT),
    PERMISSION_DENIED("PRT-004", "没有打印模板维护权限", HttpStatus.FORBIDDEN),
    PDF_UNAVAILABLE("PRT-005", "离线 PDF 生成失败", HttpStatus.SERVICE_UNAVAILABLE),
    MAINTENANCE_LOCKED("PRT-006", "系统维护期间不能开始批量打印", HttpStatus.SERVICE_UNAVAILABLE);
    private final String code;
    private final String message;
    private final HttpStatus status;

    PrintErrors(String code, String message, HttpStatus status) {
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

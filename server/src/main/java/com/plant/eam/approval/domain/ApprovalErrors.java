package com.plant.eam.approval.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum ApprovalErrors implements ErrorCode {
    FLOW_UNAVAILABLE("APV-001", "审批流未发布或与单据类型不匹配", HttpStatus.UNPROCESSABLE_ENTITY),
    TASK_NOT_CREATED("APV-002", "审批流程未生成待办任务", HttpStatus.UNPROCESSABLE_ENTITY);

    private final String code;
    private final String message;
    private final HttpStatus status;

    ApprovalErrors(String code, String message, HttpStatus status) {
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

package com.plant.eam.lifecycle.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum LifecycleErrors implements ErrorCode {
    ACTION_NOT_ALLOWED("LC-001", "当前状态不允许执行此动作", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus status;

    LifecycleErrors(String code, String message, HttpStatus status) {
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

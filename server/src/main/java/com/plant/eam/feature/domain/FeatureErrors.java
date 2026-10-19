package com.plant.eam.feature.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum FeatureErrors implements ErrorCode {
    MODULE_NOT_TOGGLEABLE("FEAT-001", "该模块不能关闭或启用", HttpStatus.CONFLICT),
    MODULE_STATE_CONFLICT("FEAT-002", "模块状态已变化，请刷新后重试", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus status;

    FeatureErrors(String code, String message, HttpStatus status) {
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

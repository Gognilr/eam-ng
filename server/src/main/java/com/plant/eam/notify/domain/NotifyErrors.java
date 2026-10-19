package com.plant.eam.notify.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum NotifyErrors implements ErrorCode {
    INVALID_EVENT("NTF-400", "通知事件或变量无效", HttpStatus.BAD_REQUEST),
    INVALID_CONFIGURATION("NTF-422", "通知规则或模板不符合配置要求", HttpStatus.UNPROCESSABLE_ENTITY),
    MESSAGE_NOT_FOUND("NTF-404", "通知消息不存在", HttpStatus.NOT_FOUND),
    ACTION_CONFLICT("NTF-409", "通知消息当前状态不允许此操作", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus status;

    NotifyErrors(String code, String message, HttpStatus status) {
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

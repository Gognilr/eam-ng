package com.plant.eam.maint.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum WorkOrderErrors implements ErrorCode {
    STATE("MAINT-001", "当前阶段不能执行该操作"),
    MISSING("MAINT-003", "缺少已确认事实或有效配置，无法继续。{0}"),
    PROJECT("MAINT-004", "需转项目，未建立承接记录，保留原工单");
    final String code, message;

    WorkOrderErrors(String code, String message) {
        this.code = code;
        this.message = message;
    }

    public String code() {
        return code;
    }

    public String message() {
        return message;
    }

    public HttpStatus status() {
        return HttpStatus.CONFLICT;
    }
}

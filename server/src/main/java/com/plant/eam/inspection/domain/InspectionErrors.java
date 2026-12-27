package com.plant.eam.inspection.domain;

import com.plant.eam.common.ErrorCode;

import org.springframework.http.HttpStatus;

public enum InspectionErrors implements ErrorCode {
    SHIFTS("INSP-001", "巡检班次配置缺失或不符合计划，请核对班首和班内偏移", HttpStatus.UNPROCESSABLE_ENTITY),
    EVENT_SOURCE("INSP-002", "缺少可核实的人工装置开停车窗口来源，不能启用事件计划", HttpStatus.CONFLICT),
    TARGET("INSP-003", "巡检引用已变化、停用或缺少有效检查项，请核对计划", HttpStatus.CONFLICT),
    FREQUENCY("INSP-004", "巡检频次或有效期无效，请核对起点、间隔和指定时刻", HttpStatus.UNPROCESSABLE_ENTITY);

    private final String code;
    private final String message;
    private final HttpStatus status;

    InspectionErrors(String code, String message, HttpStatus status) {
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

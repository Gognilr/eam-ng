package com.plant.eam.inspection.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum InspectionErrors implements ErrorCode {
    ANOMALY_STAGE("INSPECTION-010", "当前异常状态或关联分支不允许此操作，请刷新", HttpStatus.CONFLICT),
    POLICY("INSPECTION-011", "异常处置策略未发布、未命中或输出无效，请核对配置", HttpStatus.UNPROCESSABLE_ENTITY),
    EVIDENCE("INSPECTION-012", "请核对现场照片、处理说明、误报原因或复查时间", HttpStatus.UNPROCESSABLE_ENTITY),
    WINDOW("INSPECTION-005", "任务窗口未到或已超过允许补交时间", HttpStatus.CONFLICT),
    TAG("INSPECTION-006", "请核对任务打卡点、标签或异常照片及说明", HttpStatus.CONFLICT),
    PHOTO("INSPECTION-007", "请补齐本人本机上传的现场照片", HttpStatus.UNPROCESSABLE_ENTITY),
    STAGE("INSPECTION-008", "当前任务或点位不能办理此操作，请刷新任务", HttpStatus.CONFLICT),
    STATE("INSPECTION-009", "设备状态已变化，请核对设备和启停登记", HttpStatus.CONFLICT),
    SHIFTS("INSPECTION-001", "巡检班次配置缺失或不符合计划，请核对班首和班内偏移", HttpStatus.UNPROCESSABLE_ENTITY),
    EVENT_SOURCE("INSPECTION-002", "缺少可核实的人工装置开停车窗口来源，不能启用事件计划", HttpStatus.CONFLICT),
    TARGET("INSPECTION-003", "巡检引用已变化、停用或缺少有效检查项，请核对计划", HttpStatus.CONFLICT),
    FREQUENCY("INSPECTION-004", "巡检频次或有效期无效，请核对起点、间隔和指定时刻", HttpStatus.UNPROCESSABLE_ENTITY);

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

    @Override
    public String responseCode() {
        // B03。仅已发布的十二个响应保留原短码，新增条目应沿用目录编号。
        return switch (this) {
            case SHIFTS,
                    EVENT_SOURCE,
                    TARGET,
                    FREQUENCY,
                    WINDOW,
                    TAG,
                    PHOTO,
                    STAGE,
                    STATE,
                    ANOMALY_STAGE,
                    POLICY,
                    EVIDENCE ->
                    "INSP-" + code.substring("INSPECTION-".length());
        };
    }

    public String message() {
        return message;
    }

    public HttpStatus status() {
        return status;
    }
}

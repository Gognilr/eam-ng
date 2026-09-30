package com.plant.eam.schedule.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum ScheduleErrors implements ErrorCode {
    RULE_INVALID("SCH-001", "周期规则无效", HttpStatus.BAD_REQUEST),
    RULE_NOT_FOUND("SCH-002", "周期规则不存在", HttpStatus.NOT_FOUND),
    DUE_NOT_FOUND("SCH-003", "到期实例不存在", HttpStatus.NOT_FOUND),
    DUE_STATE_CONFLICT("SCH-004", "到期实例状态已变化", HttpStatus.CONFLICT),
    DUE_GENERATION_CONFLICT("SCH-005", "到期实例已经关联其他单据", HttpStatus.CONFLICT),
    DUE_HANDLER_UNAVAILABLE("SCH-006", "周期任务所属模块未提供到期处理器", HttpStatus.SERVICE_UNAVAILABLE),
    RUNTIME_PROVIDER_UNAVAILABLE("SCH-007", "周期任务所属设备未提供运行小时", HttpStatus.SERVICE_UNAVAILABLE),
    RULE_CALCULATION_FAILED("SCH-008", "周期规则无法计算下次到期时间", HttpStatus.UNPROCESSABLE_ENTITY),
    ONE_TIME_TASK_INVALID("SCH-009", "一次性定时任务未登记、未实现或参数无效", HttpStatus.BAD_REQUEST),
    JOB_NOT_FOUND("SCH-010", "定时任务不存在", HttpStatus.NOT_FOUND),
    JOB_NOT_RUNNABLE("SCH-011", "定时任务不能手动排期或已有待执行请求", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus status;

    ScheduleErrors(String code, String message, HttpStatus status) {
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

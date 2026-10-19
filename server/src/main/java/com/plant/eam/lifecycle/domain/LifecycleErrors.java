package com.plant.eam.lifecycle.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum LifecycleErrors implements ErrorCode {
    ACTION_NOT_ALLOWED("LC-001", "当前状态不允许执行此动作", HttpStatus.CONFLICT),
    COMMENT_REQUIRED("LC-002", "此动作必须填写意见", HttpStatus.UNPROCESSABLE_ENTITY),
    GUARD_REJECTED("LC-003", "状态转换条件不满足：{0}", HttpStatus.UNPROCESSABLE_ENTITY),
    RETURN_TARGET_INVALID("LC-004", "只能退回到已经经过且没有跳过的阶段", HttpStatus.CONFLICT),
    ONLINE_REQUIRED("LC-005", "此动作只能在线执行", HttpStatus.CONFLICT),
    STAGE_RULE_INVALID("LC-006", "阶段规则无法安全求值：{0}", HttpStatus.UNPROCESSABLE_ENTITY),
    LINK_ALREADY_EXISTS("LC-007", "单据关联已存在", HttpStatus.CONFLICT),
    LINK_REASON_REQUIRED("LC-008", "解除单据关联必须填写原因", HttpStatus.UNPROCESSABLE_ENTITY),
    SUMMARY_PROVIDER_UNAVAILABLE("LC-009", "单据摘要提供方未注册", HttpStatus.INTERNAL_SERVER_ERROR),
    TODO_LIMIT_INVALID("LC-010", "待办数量上限不能为负数", HttpStatus.BAD_REQUEST);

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

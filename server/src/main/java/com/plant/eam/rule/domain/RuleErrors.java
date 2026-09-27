package com.plant.eam.rule.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum RuleErrors implements ErrorCode {
    VERSION_UNAVAILABLE("RULE-001", "规则集或版本不可用：{0}", HttpStatus.UNPROCESSABLE_ENTITY),
    NO_RULE_MATCHED("RULE-002", "没有规则行命中：{0}", HttpStatus.UNPROCESSABLE_ENTITY),
    EVALUATION_DATA_INVALID("RULE-003", "规则配置或求值结果处理失败", HttpStatus.INTERNAL_SERVER_ERROR);

    private final String code;
    private final String message;
    private final HttpStatus status;

    RuleErrors(String code, String message, HttpStatus status) {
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
